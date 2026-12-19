package com.watchmemo.recorder;

/**
 * Voice-band-aware Voice Activity Detector (VAD) supporting both 8kHz (sniffing) and 16kHz (recording).
 * Combines:
 *  1. Adaptive ambient noise floor RMS threshold
 *  2. Zero-crossing rate (ZCR) bounds for speech
 *  3. Radix-2 FFT spectral energy ratio in human speech band (300Hz - 3400Hz)
 *  4. Spectral flatness check to reject steady broadband white noise / fan / AC hum
 */
public class VoiceBandVad {

    private final int sampleRate;
    private final int fftSize;
    private final double[] real;
    private final double[] imag;
    private final double[] window;
    private final int voiceBinLow;
    private final int voiceBinHigh;
    private final int lowRumbleBinHigh;

    private double noiseFloor = 200.0;
    private int lastLevel = 0;

    public VoiceBandVad(int sampleRate) {
        this.sampleRate = sampleRate;
        this.fftSize = (sampleRate <= 8000) ? 256 : 512;
        this.real = new double[fftSize];
        this.imag = new double[fftSize];
        this.window = new double[fftSize];
        for (int i = 0; i < fftSize; i++) {
            window[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (fftSize - 1)));
        }
        double binHz = (double) sampleRate / fftSize;
        this.lowRumbleBinHigh = Math.max(1, (int) Math.floor(250.0 / binHz));
        this.voiceBinLow = Math.max(2, (int) Math.floor(300.0 / binHz));
        this.voiceBinHigh = Math.min(fftSize / 2 - 1, (int) Math.ceil(3400.0 / binHz));
    }

    public void reset() {
        noiseFloor = 200.0;
        lastLevel = 0;
    }

    public int getLastLevel() {
        return lastLevel;
    }

    public boolean isHumanVoice(short[] pcm, int count) {
        if (count <= 0) return false;

        long sumSq = 0;
        int zeroCrossings = 0;
        short prev = pcm[0];
        for (int i = 0; i < count; i++) {
            int s = pcm[i];
            sumSq += (long) s * s;
            if ((s >= 0 && prev < 0) || (s < 0 && prev >= 0)) {
                zeroCrossings++;
            }
            prev = pcm[i];
        }

        double rms = Math.sqrt((double) sumSq / count);
        lastLevel = (int) Math.min(100, Math.max(0, (rms / 3500.0) * 100.0));

        // Adaptive amplitude threshold (480 floor filters quiet-room typing & page flips)
        double threshold = Math.max(480.0, noiseFloor * 2.4);
        if (rms <= threshold) {
            updateNoiseFloor(rms);
            return false;
        }

        // Zero-crossing ratio bounds (human speech typically 0.015..0.38)
        double zcr = (double) zeroCrossings / count;
        if (zcr < 0.012 || zcr > 0.42) {
            updateNoiseFloor(rms * 0.8);
            return false;
        }

        // Prepare FFT frame from the audio samples
        int copyLen = Math.min(count, fftSize);
        for (int i = 0; i < copyLen; i++) {
            real[i] = pcm[i] * window[i];
            imag[i] = 0.0;
        }
        for (int i = copyLen; i < fftSize; i++) {
            real[i] = 0.0;
            imag[i] = 0.0;
        }

        fft(real, imag);

        double totalEnergy = 1e-9;
        double voiceEnergy = 0.0;
        double rumbleEnergy = 0.0;
        double logPowerSum = 0.0;
        int voiceBins = 0;

        int half = fftSize / 2;
        for (int k = 1; k < half; k++) {
            double power = real[k] * real[k] + imag[k] * imag[k] + 1e-9;
            totalEnergy += power;
            if (k <= lowRumbleBinHigh) {
                rumbleEnergy += power;
            }
            if (k >= voiceBinLow && k <= voiceBinHigh) {
                voiceEnergy += power;
                logPowerSum += Math.log(power);
                voiceBins++;
            }
        }

        double voiceRatio = voiceEnergy / totalEnergy;
        double rumbleRatio = rumbleEnergy / totalEnergy;

        // Spectral flatness in voice band: white noise -> close to 1.0; harmonic human speech -> low (< 0.45)
        double meanPower = voiceEnergy / Math.max(1, voiceBins);
        double geomMean = Math.exp(logPowerSum / Math.max(1, voiceBins));
        double flatness = geomMean / Math.max(1e-9, meanPower);

        boolean speech = (voiceRatio >= 0.48)
                && (rumbleRatio <= 0.45)
                && (flatness <= 0.55);

        if (!speech) {
            updateNoiseFloor(rms);
        }
        return speech;
    }

    private void updateNoiseFloor(double rms) {
        noiseFloor = noiseFloor * 0.94 + rms * 0.06;
        if (noiseFloor < 110.0) noiseFloor = 110.0;
        if (noiseFloor > 2400.0) noiseFloor = 2400.0;
    }

    private static void fft(double[] re, double[] im) {
        int n = re.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if (i < j) {
                double tr = re[i]; re[i] = re[j]; re[j] = tr;
                double ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double ang = -2.0 * Math.PI / len;
            double wlenRe = Math.cos(ang);
            double wlenIm = Math.sin(ang);
            for (int i = 0; i < n; i += len) {
                double wRe = 1.0;
                double wIm = 0.0;
                int half = len >> 1;
                for (int k = 0; k < half; k++) {
                    double uRe = re[i + k];
                    double uIm = im[i + k];
                    double vRe = re[i + k + half] * wRe - im[i + k + half] * wIm;
                    double vIm = re[i + k + half] * wIm + im[i + k + half] * wRe;
                    re[i + k] = uRe + vRe;
                    im[i + k] = uIm + vIm;
                    re[i + k + half] = uRe - vRe;
                    im[i + k + half] = uIm - vIm;
                    double nextWRe = wRe * wlenRe - wIm * wlenIm;
                    wIm = wRe * wlenIm + wIm * wlenRe;
                    wRe = nextWRe;
                }
            }
        }
    }
}
