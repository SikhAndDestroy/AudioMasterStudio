# AudioMaster Studio

Professional-grade Android audio recording, restoration, non-destructive editing, and mastering studio built with **Kotlin**, **Jetpack Compose (Material 3)**, a real-time **C++20 / Android Oboe / JNI PCM DSP pipeline**, **Room**, **CameraX**, and **FFmpeg**.

## Architecture Highlights

### 1. Real-Time Native C++20 Audio & DSP Pipeline (`app/src/main/cpp/`)
- **Android Oboe Full-Duplex Engine (`engine/OboeAudioEngine.cpp`):** Low-latency exclusive/shared audio I/O with explicit hardware `AudioDeviceInfo.id` routing, wait-free SPSC lock-free ring buffers, dedicated 24-bit/48 kHz PCM WAV disk writer (with TPDF dithering), and latency-safe live input monitoring.
- **Modular Reorderable Mastering & Restoration Chain (`dsp/MasterDspChain.h`):**
  1. **8-Band Parametric EQ (`dsp/ParametricEq.h`):** Double-precision Direct Form II Transposed RBJ biquads (HPF, LPF, Low/High Shelf, Bell, Notch) with exact analytical magnitude curve evaluation and pre/post **2048-point Radix-2 Hann-windowed FFT** spectrum analysis.
  2. **Single-Band & 4-Band Multiband Dynamic Compressor (`dsp/MultibandCompressor.h`):** Phase-coherent **Linkwitz-Riley 4th-order (24 dB/oct)** allpass-aligned crossover network summing flat within ±0.001 dB, with per-band soft-knee quadratic gain reduction, decoupled attack/release ballistics, Solo/Mute/Bypass, and real-time GR meters.
  3. **Harmonic Saturation & Exciter (`dsp/HarmonicSaturator.h`):** 2× oversampled half-band FIR upsampling/downsampling with Analog Tape and Vacuum Tube asymmetric harmonic waveshaping, DC blocker, and high-frequency harmonic exciter.
  4. **Stereo Imager & Phase Analyzer (`dsp/StereoImager.h`):** Mid/Side width matrix (0%–200%), LR4 sub-bass Mono-Maker crossover, real-time Pearson Phase Correlation meter (`[-1, +1]`), and Lissajous vectorscope (goniometer).
  5. **Audio Restoration (`dsp/AudioRestorer.h`):** 1024-pt 75%-overlap STFT Wiener spectral denoiser with Noise Print learning (from selection or live room tone), 50/60 Hz 4-harmonic De-Hum notch bank, 24 dB/oct Rumble HPF, and impulse De-Click suppressor.
  6. **True-Peak Look-Ahead Limiter (`dsp/TruePeakLimiter.h`):** 4× oversampled polyphase FIR true-peak detector + 5 ms look-ahead delay + adaptive release brickwall ceiling limiter.
  7. **ITU-R BS.1770-4 Loudness Metering (`dsp/LoudnessMeter.h`):** K-weighted Momentary (400 ms), Short-Term (3 s), and Gated Integrated LUFS plus 4× True-Peak (dBTP) and automatic loudness-matched 5 ms equal-power **A/B Bypass**.

### 2. Non-Destructive Timeline & Editing (`domain/editor/TimelineEngine.kt` & `engine/TimelineRenderer.h`)
- Sample-accurate clip Edit Decision List (EDL) with pinch-to-zoom multi-touch waveform canvas, scrubbing, selection handles, Trim, Split, Cut, Copy/Paste, per-clip gain, Linear & Logarithmic Fade-In/Fade-Out curves, and persistent Room-backed Undo/Redo stack.

### 3. Hardware I/O, Album Art & Multi-Format Export
- **Hardware Routing (`audio/AudioDeviceManager.kt`):** Real-time `AudioManager` / `AudioDeviceCallback` device enumeration (Built-in Mic, USB Audio Interfaces, Wired Headsets, Bluetooth SCO/A2DP/BLE, Speakers) with hot-plugging and acoustic feedback protection.
- **Album Art Studio (`ui/artwork/AlbumArtStudio.kt`):** CameraX 1:1 square photo capture + Android Photo Picker interactive square cropper, stored alongside project metadata & edit history in Room.
- **FFmpeg Export (`audio/FFmpegExporter.kt`):** Offline 24-bit DSP bounce encoded to WAV (16/24-bit), FLAC, MP3 (LAME), AAC/M4A, or Opus with metadata tags, embedded album art, real FFmpeg progress statistics, and MediaStore / ShareSheet export.

## Building & Testing

```bash
# 1. Run standalone native C++20 DSP mathematical verification suite
g++ -std=c++20 -O2 -Wall -Wextra -Iapp/src/main/cpp \
    app/src/main/cpp/tests/dsp_verification_test.cpp -o /tmp/dsp_verification_test \
    && /tmp/dsp_verification_test

# 2. Build Android Debug APK & run Kotlin unit tests
./gradlew assembleDebug testDebugUnitTest
```
