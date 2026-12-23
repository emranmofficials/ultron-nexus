package com.ultron.nexus;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Privacy-first on-device Voice ID inspired by OpenUltron's voice_id.py.
 * Captures a short 2s mic snippet locally, extracts an L2-normalized spectral
 * feature vector (RMS, ZCR, 8 Goertzel frequency-band energies), and discards
 * raw audio immediately — nothing ever leaves the phone.
 */
public final class VoiceIdManager {
    private static final String PREFS = "ultron_voice_id_prefs";
    private static final String KEY_VEC = "enrolled_vec";
    private static final int SAMPLE_RATE = 16000;
    private static final int[] BAND_FREQS = {120, 220, 350, 520, 780, 1150, 1700, 2500};

    private final SharedPreferences prefs;

    public VoiceIdManager(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean isEnrolled() {
        return !prefs.getString(KEY_VEC, "").isEmpty();
    }

    public void clear() {
        prefs.edit().remove(KEY_VEC).apply();
    }

    public JSONObject status() {
        JSONObject o = new JSONObject();
        try {
            o.put("enrolled", isEnrolled());
            o.put("on_device_only", true);
        } catch (Exception ignored) {}
        return o;
    }

    public JSONObject enroll() {
        JSONObject out = new JSONObject();
        try {
            double[] vec = captureAndExtract(2200);
            if (vec == null) {
                return out.put("ok", false).put("error", "Mic capture failed or silence detected. Grant RECORD_AUDIO and speak clearly.");
            }
            JSONArray arr = new JSONArray();
            for (double v : vec) arr.put(v);
            prefs.edit().putString(KEY_VEC, arr.toString()).apply();
            return out.put("ok", true).put("enrolled", true).put("message", "Voiceprint saved locally (numeric vector only — audio discarded).");
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    public JSONObject verify() {
        JSONObject out = new JSONObject();
        try {
            String raw = prefs.getString(KEY_VEC, "");
            if (raw.isEmpty()) {
                return out.put("ok", false).put("error", "No voiceprint enrolled yet.");
            }
            JSONArray arr = new JSONArray(raw);
            double[] ref = new double[arr.length()];
            for (int i = 0; i < arr.length(); i++) ref[i] = arr.getDouble(i);

            double[] cur = captureAndExtract(2000);
            if (cur == null) {
                return out.put("ok", false).put("error", "Mic capture failed or too quiet.");
            }
            double sim = cosine(ref, cur);
            boolean matched = sim >= 0.80;
            return out.put("ok", true)
                    .put("matched", matched)
                    .put("similarity", Math.round(sim * 1000.0) / 1000.0)
                    .put("message", matched ? "Owner voice matched." : "Voice mismatch — ignored.");
        } catch (Exception e) {
            try { return out.put("ok", false).put("error", e.getMessage()); }
            catch (Exception ignored) { return out; }
        }
    }

    @SuppressLint("MissingPermission")
    private double[] captureAndExtract(int durationMs) {
        int bufSize = Math.max(AudioRecord.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096);
        int totalSamples = (SAMPLE_RATE * durationMs) / 1000;
        short[] audio = new short[totalSamples];
        AudioRecord rec = null;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) return null;
            rec.startRecording();
            int read = 0;
            while (read < totalSamples) {
                int r = rec.read(audio, read, Math.min(bufSize / 2, totalSamples - read));
                if (r <= 0) break;
                read += r;
            }
            rec.stop();
            if (read < SAMPLE_RATE / 3) return null;
            return extractFeatures(audio, read);
        } catch (Exception e) {
            return null;
        } finally {
            if (rec != null) {
                try { rec.release(); } catch (Exception ignored) {}
            }
        }
    }

    private double[] extractFeatures(short[] s, int n) {
        double sumSq = 0;
        int zcr = 0;
        for (int i = 0; i < n; i++) {
            double v = s[i] / 32768.0;
            sumSq += v * v;
            if (i > 0 && ((s[i] >= 0) != (s[i - 1] >= 0))) zcr++;
        }
        double rms = Math.sqrt(sumSq / n);
        if (rms < 0.008) return null; // silence

        double[] vec = new double[BAND_FREQS.length + 2];
        vec[0] = rms * 4.0;
        vec[1] = (double) zcr / n * 4.0;
        int win = Math.min(n, 4096);
        int start = (n - win) / 2;
        for (int b = 0; b < BAND_FREQS.length; b++) {
            vec[b + 2] = goertzelPower(s, start, win, BAND_FREQS[b]);
        }
        double norm = 0;
        for (double x : vec) norm += x * x;
        norm = Math.sqrt(norm);
        if (norm <= 0) return null;
        for (int i = 0; i < vec.length; i++) vec[i] /= norm;
        return vec;
    }

    private double goertzelPower(short[] s, int start, int len, int freq) {
        double w = (2.0 * Math.PI * freq) / SAMPLE_RATE;
        double coeff = 2.0 * Math.cos(w);
        double q1 = 0, q2 = 0;
        for (int i = start; i < start + len; i++) {
            double x = s[i] / 32768.0;
            double q0 = coeff * q1 - q2 + x;
            q2 = q1;
            q1 = q0;
        }
        double mag = Math.sqrt(Math.max(0, q1 * q1 + q2 * q2 - q1 * q2 * coeff));
        return Math.log1p(mag);
    }

    private double cosine(double[] a, double[] b) {
        double dot = 0, na = 0, nb = 0;
        int m = Math.min(a.length, b.length);
        for (int i = 0; i < m; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return (na > 0 && nb > 0) ? dot / (Math.sqrt(na) * Math.sqrt(nb)) : 0;
    }
}
