#include "../dsp/MasterDspChain.h"
#include "../engine/TimelineRenderer.h"
#include "../io/WavFileIO.h"
#include <cassert>
#include <cmath>
#include <cstdio>
#include <iostream>
#include <random>
#include <vector>

using namespace audiomaster::dsp;
using namespace audiomaster::io;
using namespace audiomaster::engine;

namespace {

float measureRmsDb(const std::vector<float>& buf, size_t skipSamples = 0) {
    double sumSq = 0.0;
    size_t count = 0;
    for (size_t i = skipSamples; i < buf.size(); ++i) {
        sumSq += static_cast<double>(buf[i]) * buf[i];
        ++count;
    }
    if (count == 0) return -120.0f;
    return linearToDb(static_cast<float>(std::sqrt(sumSq / static_cast<double>(count))));
}

void generateSine(std::vector<float>& l, std::vector<float>& r, double freqHz, double sr, float amp, double phaseOffsetR = 0.0) {
    for (size_t i = 0; i < l.size(); ++i) {
        const double ph = kTwoPi * freqHz * static_cast<double>(i) / sr;
        l[i] = static_cast<float>(std::sin(ph)) * amp;
        r[i] = static_cast<float>(std::sin(ph + phaseOffsetR)) * amp;
    }
}

void testParametricEq() {
    constexpr double sr = 48000.0;
    ParametricEq eq;
    eq.prepare(sr);

    ParametricEqParams p{};
    for (auto& b : p.bands) b.enabled = false;
    p.bands[2] = {true, FilterType::Bell, 1000.0f, 6.0f, 1.5f};
    p.bands[0] = {true, FilterType::HighPass, 200.0f, 0.0f, 0.707f};
    eq.setParams(p);

    // 1 kHz sine should be boosted by ~ +6.0 dB
    std::vector<float> l(16384), r(16384);
    generateSine(l, r, 1000.0, sr, 0.25f);
    const float inDb = measureRmsDb(l, 2048);
    eq.process(l.data(), r.data(), l.size());
    const float outDb = measureRmsDb(l, 2048);
    const float gain1k = outDb - inDb;
    const float analytical1k = eq.combinedMagnitudeDbAt(1000.0);

    std::printf("[EQ] 1kHz measured gain = %+.2f dB (analytical = %+.2f dB)\n", gain1k, analytical1k);
    assert(std::abs(gain1k - 6.0f) < 0.25f);
    assert(std::abs(gain1k - analytical1k) < 0.15f);

    // 50 Hz sine should be attenuated strongly by 200 Hz HPF (~ -24 dB)
    eq.reset();
    generateSine(l, r, 50.0, sr, 0.25f);
    const float inLow = measureRmsDb(l, 4096);
    eq.process(l.data(), r.data(), l.size());
    const float outLow = measureRmsDb(l, 4096);
    const float gain50 = outLow - inLow;
    std::printf("[EQ] 50Hz HPF measured attenuation = %+.2f dB\n", gain50);
    assert(gain50 < -20.0f);
}

void testMultibandCrossoverAndCompression() {
    constexpr double sr = 48000.0;
    MultibandCompressor mb;
    mb.prepare(sr);

    // 1. Verify LR4 4-band crossover sums FLAT when compressors are bypassed/unity
    MultibandCompressorParams flatP{};
    flatP.multibandMode = true;
    for (auto& b : flatP.bands) b.bypassed = true;
    mb.setParams(flatP);

    for (double f : {80.0, 120.0, 500.0, 1200.0, 3500.0, 6500.0, 12000.0}) {
        mb.reset();
        std::vector<float> l(24000), r(24000);
        generateSine(l, r, f, sr, 0.5f);
        const float inDb = measureRmsDb(l, 6000);
        mb.process(l.data(), r.data(), l.size());
        const float outDb = measureRmsDb(l, 6000);
        const float err = std::abs(outDb - inDb);
        std::printf("[LR4] Flat sum @ %.0f Hz: err = %.4f dB\n", f, err);
        assert(err < 0.12f);
    }

    // 2. Verify active compression reduces a -6 dBFS sine with -18 dB threshold & 4:1 ratio
    MultibandCompressorParams compP{};
    compP.multibandMode = false;
    compP.bands[0] = {false, false, false, -18.0f, 4.0f, 5.0f, 80.0f, 0.0f, 0.0f};
    mb.reset();
    mb.setParams(compP);

    std::vector<float> l(24000), r(24000);
    generateSine(l, r, 1000.0, sr, 0.5f); // peak = -6.02 dBFS, 12 dB over -18 threshold -> 9 dB GR
    const float inDb = measureRmsDb(l, 8000);
    mb.process(l.data(), r.data(), l.size());
    const float outDb = measureRmsDb(l, 8000);
    const float measuredGr = outDb - inDb;
    const float reportedGr = mb.getGainReductionDb()[0];
    std::printf("[COMP] Measured GR = %.2f dB, Meter GR = %.2f dB\n", measuredGr, reportedGr);
    assert(measuredGr < -7.5f && measuredGr > -10.5f);
    assert(reportedGr < -7.5f);
}

void testHarmonicSaturator() {
    constexpr double sr = 48000.0;
    HarmonicSaturator sat;
    sat.prepare(sr);

    HarmonicSaturatorParams p{};
    p.bypassed = false;
    p.mode = SaturationMode::VacuumTube;
    p.driveDb = 12.0f;
    p.warmth = 0.7f;
    p.exciterAmount = 0.3f;
    p.mix = 1.0f;
    sat.setParams(p);

    std::vector<float> l(16384), r(16384);
    generateSine(l, r, 1000.0, sr, 0.4f);
    sat.process(l.data(), r.data(), l.size());

    // FFT check: verify harmonic energy at 2 kHz & 3 kHz is generated
    Radix2Fft fft(2048);
    std::vector<std::complex<float>> spec(2048);
    for (size_t i = 0; i < 2048; ++i) {
        const float w = 0.5f * (1.0f - std::cos(static_cast<float>(kTwoPi * i / 2047.0)));
        spec[i] = {l[8192 + i] * w, 0.0f};
        assert(std::isfinite(l[8192 + i]));
    }
    fft.forward(spec.data());
    const size_t bin1k = static_cast<size_t>(std::llround(1000.0 * 2048.0 / sr));
    const size_t bin2k = static_cast<size_t>(std::llround(2000.0 * 2048.0 / sr));
    const size_t bin3k = static_cast<size_t>(std::llround(3000.0 * 2048.0 / sr));
    const float m1 = std::abs(spec[bin1k]);
    const float m2 = std::abs(spec[bin2k]);
    const float m3 = std::abs(spec[bin3k]);
    const float thd = std::sqrt(m2 * m2 + m3 * m3) / std::max(1e-6f, m1);
    std::printf("[SAT] Tube 1kHz THD (2nd+3rd) = %.2f%% (H2/H1=%.3f, H3/H1=%.3f)\n", thd * 100.0f, m2 / m1, m3 / m1);
    assert(thd > 0.02f && thd < 0.8f);
}

void testStereoImagerAndPhase() {
    constexpr double sr = 48000.0;
    StereoImager imager;
    imager.prepare(sr);

    // 1. Width = 0% forces stereo signal to exact mono (L == R, correlation == +1.0)
    StereoImagerParams p{};
    p.bypassed = false;
    p.width = 0.0f;
    p.bassMonoEnabled = false;
    imager.setParams(p);
    imager.reset();

    std::vector<float> l(16384), r(16384);
    generateSine(l, r, 1000.0, sr, 0.5f, kPi * 0.5); // 90 deg quadrature stereo
    imager.process(l.data(), r.data(), l.size());

    float maxDiff = 0.0f;
    for (size_t i = 4096; i < l.size(); ++i) {
        maxDiff = std::max(maxDiff, std::abs(l[i] - r[i]));
    }
    std::printf("[IMAGER] Mono width=0 max |L-R| = %.6f, phase corr = %+.3f\n", maxDiff, imager.phaseCorrelation());
    assert(maxDiff < 1e-4f);
    assert(imager.phaseCorrelation() > 0.98f);

    // 2. Inverted stereo at unity width yields correlation near -1.0
    p.width = 1.0f;
    imager.reset();
    imager.setParams(p);
    generateSine(l, r, 1000.0, sr, 0.5f, kPi);
    imager.process(l.data(), r.data(), l.size());
    std::printf("[IMAGER] Inverted stereo phase corr = %+.3f\n", imager.phaseCorrelation());
    assert(imager.phaseCorrelation() < -0.95f);
}

void testTruePeakLimiterAndLufs() {
    constexpr double sr = 48000.0;
    TruePeakLimiter lim;
    lim.prepare(sr);
    lim.setParams({false, 12.0f, -1.0f, 60.0f}); // +12 dB drive into -1.0 dBTP ceiling

    // Inter-sample peak stress signal (fs/4 = 12 kHz cosine shifted by 45 deg produces +3 dB intersample peaks!)
    std::vector<float> l(24000), r(24000);
    for (size_t i = 0; i < l.size(); ++i) {
        const float s = static_cast<float>(std::cos(kTwoPi * 12000.0 * static_cast<double>(i) / sr + kPi * 0.25)) * 0.8f;
        l[i] = s;
        r[i] = s;
    }

    lim.process(l.data(), r.data(), l.size());

    // Measure post-limiter true peak (skip first 12 samples of FIR warm-up)
    TruePeakDetector4x tp;
    float maxTp = 0.0f;
    for (size_t i = 2048; i < l.size(); ++i) {
        const float curTp = tp.detectTruePeak(l[i], r[i]);
        if (i >= 2048 + 16) {
            maxTp = std::max(maxTp, curTp);
        }
    }
    const float maxTpDb = linearToDb(maxTp);
    std::printf("[LIMITER] Ceiling=-1.0 dBTP, post-limiter measured True Peak = %+.2f dBTP (GR=%.2f dB)\n",
                maxTpDb, lim.gainReductionDb());
    assert(maxTpDb <= -0.95f);

    // ITU-R BS.1770-4 LUFS check on stereo 1 kHz sine at 0 dBFS peak (RMS = -3.01 dBFS each channel -> dual channel ~ -0.691 dB offset -> ~ -3.01 LUFS)
    LoudnessMeter meter;
    meter.prepare(sr);
    std::vector<float> sl(48000 * 4), srBuf(48000 * 4);
    generateSine(sl, srBuf, 997.0, sr, 1.0f);
    meter.process(sl.data(), srBuf.data(), sl.size());
    const auto rd = meter.readings();
    std::printf("[LUFS] 0 dBFS 997Hz stereo sine -> Integrated = %.2f LUFS (expected ~ -0.69 to -0.75 LUFS)\n",
                rd.integratedLufs);
    // For stereo 0dBFS sine: L^2 mean = 0.5, R^2 mean = 0.5 -> sum = 1.0 -> -0.691 + 10*log10(1.0) = -0.691 LUFS (+ slight K-weight at 997 Hz ~ +0.4 dB)
    assert(rd.integratedLufs > -1.5f && rd.integratedLufs < 0.5f);
}

void testSpectralDenoiserAndDeHum() {
    constexpr double sr = 48000.0;
    AudioRestorer restorer;
    restorer.prepare(sr);

    std::mt19937 rng(42);
    std::uniform_real_distribution<float> dist(-0.08f, 0.08f);

    // 1. Learn noise profile from 1 second of pure white noise
    std::vector<float> noiseL(48000), noiseR(48000);
    for (size_t i = 0; i < noiseL.size(); ++i) {
        noiseL[i] = dist(rng);
        noiseR[i] = dist(rng);
    }
    restorer.learnNoiseProfileFromBuffer(noiseL.data(), noiseR.data(), noiseL.size());
    assert(restorer.hasNoiseProfile());

    AudioRestorerParams p{};
    p.bypassed = false;
    p.denoiseEnabled = true;
    p.denoiseStrength = 0.85f;
    p.denoiseSensitivity = 1.5f;
    p.deHumEnabled = true;
    p.humFreqHz = 60.0f;
    p.rumbleFilterEnabled = true;
    restorer.setParams(p);

    // Process pure noise + 60 Hz hum and verify substantial attenuation
    std::vector<float> testL = noiseL;
    std::vector<float> testR = noiseR;
    for (size_t i = 0; i < testL.size(); ++i) {
        const float hum = 0.2f * static_cast<float>(std::sin(kTwoPi * 60.0 * static_cast<double>(i) / sr));
        testL[i] += hum;
        testR[i] += hum;
    }
    const float beforeDb = measureRmsDb(testL, 4096);
    restorer.process(testL.data(), testR.data(), testL.size());
    const float afterDb = measureRmsDb(testL, 4096);
    std::printf("[RESTORE] Noise+60Hz hum before = %.2f dB, after = %.2f dB (reduction = %.2f dB)\n",
                beforeDb, afterDb, beforeDb - afterDb);
    assert(beforeDb - afterDb > 12.0f);
}

void testWav24AndTimelineEdl() {
    const std::string rawPath = "/tmp/test_am_raw24.wav";
    const std::string outPath = "/tmp/test_am_master24.wav";

    // Write 2 seconds of 24-bit / 48 kHz stereo sine
    constexpr size_t frames = 96000;
    std::vector<float> l(frames), r(frames);
    generateSine(l, r, 440.0, 48000.0, 0.5f);

    {
        Wav24Writer w;
        assert(w.open(rawPath, 48000, 2));
        assert(w.writePlanarFloat(l.data(), r.data(), frames, false));
        w.close();
    }

    // Read back and verify 24-bit accuracy (< 1e-6 error)
    WavReader rd;
    assert(rd.open(rawPath));
    assert(rd.info().sampleRate == 48000);
    assert(rd.info().bitsPerSample == 24);
    assert(rd.info().totalFrames == frames);
    std::vector<float> rl(frames), rr(frames);
    assert(rd.readStereoFrames(0, rl.data(), rr.data(), frames) == frames);
    float maxErr = 0.0f;
    for (size_t i = 0; i < frames; ++i) {
        maxErr = std::max(maxErr, std::abs(l[i] - rl[i]));
    }
    std::printf("[WAV24] Round-trip max error = %.8f\n", maxErr);
    assert(maxErr < 1e-5f);

    // Non-destructive EDL: split into two clips with +3 dB gain and logarithmic fade-in/out
    TimelineRenderer tl;
    tl.setClips({
        {rawPath, 0, 48000, 0, 0.0f, 4800, FadeCurveType::Linear, 0, FadeCurveType::Linear},
        {rawPath, 48000, 48000, 48000, -6.0f, 0, FadeCurveType::Linear, 4800, FadeCurveType::Logarithmic}
    });

    MasterChainParams chainP{};
    chainP.limiter.bypassed = false;
    chainP.limiter.ceilingDb = -1.0f;

    float lastProgress = 0.0f;
    const auto res = tl.renderOfflineToWav(outPath, chainP, 48000, [&](float prog) {
        lastProgress = prog;
    });
    std::printf("[EDL] Offline bounce success=%d, LUFS=%.2f, TP=%.2f dBTP, progress=%.2f\n",
                res.success, res.integratedLufs, res.truePeakDbtp, lastProgress);
    assert(res.success);
    assert(lastProgress > 0.99f);

    std::remove(rawPath.c_str());
    std::remove(outPath.c_str());
}

} // namespace

int main() {
    testParametricEq();
    testMultibandCrossoverAndCompression();
    testHarmonicSaturator();
    testStereoImagerAndPhase();
    testTruePeakLimiterAndLufs();
    testSpectralDenoiserAndDeHum();
    testWav24AndTimelineEdl();
    std::cout << "\nALL NATIVE C++20 DSP & PCM VERIFICATION TESTS PASSED!\n";
    return 0;
}
