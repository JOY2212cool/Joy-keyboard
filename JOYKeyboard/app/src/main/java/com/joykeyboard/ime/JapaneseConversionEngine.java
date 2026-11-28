package com.joykeyboard.ime;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import com.google.android.apps.inputmethod.libs.mozc.session.MozcJNI;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Command;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.CompositionMode;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Input;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.KeyEvent;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Output;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Request;
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.SessionCommand;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Offline Japanese Romaji -> Hiragana/Kanji conversion backed by the Mozc OSS engine.
 * All native calls are serialized by the owning IME service's single-thread executor.
 */
final class JapaneseConversionEngine {
    private static final String TAG = "JOY-Mozc";
    private static final String KEY_ALIAS = "joy_mozc_profile_key_v1";
    private static final String KEY_FILE = "mozc-profile-key.bin";
    private static final int GCM_NONCE_BYTES = 12;
    private static final int PROFILE_KEY_BYTES = 32;

    static final class Candidate {
        final int id;
        final String text;
        Candidate(int id, String text) { this.id = id; this.text = text; }
    }

    static final class State {
        final String committedText;
        final String preedit;
        final String reading;
        final List<Candidate> candidates;
        final boolean consumed;
        State(String committedText, String preedit, String reading,
              List<Candidate> candidates, boolean consumed) {
            this.committedText = committedText;
            this.preedit = preedit;
            this.reading = reading;
            this.candidates = candidates;
            this.consumed = consumed;
        }
        boolean hasComposition() { return !preedit.isEmpty(); }
    }

    private final Context context;
    private long sessionId;
    private boolean ready;

    JapaneseConversionEngine(Context context) {
        this.context = context.getApplicationContext();
    }

    synchronized boolean initialize() {
        if (ready) return true;
        try {
            System.loadLibrary("mozc");
            if (!MozcJNI.initialize()) throw new IllegalStateException("Mozc JNI registration failed");

            File profile = new File(context.getFilesDir(), "mozc");
            if (!profile.exists() && !profile.mkdirs()) {
                throw new IllegalStateException("Cannot create Mozc profile directory");
            }
            File data = extractDataFile();
            byte[] profileKey = getOrCreateProfileKey();
            if (profileKey != null && !MozcJNI.setEncryptionKey(profileKey)) {
                Log.w(TAG, "Mozc profile encryption key was rejected; conversion will continue without history persistence");
            }
            if (!MozcJNI.onPostLoad(profile.getAbsolutePath(), data.getAbsolutePath())) {
                throw new IllegalStateException("Mozc native engine failed to load");
            }

            Request request = Request.newBuilder()
                    .setSpecialRomanjiTable(Request.SpecialRomanjiTable.QWERTY_MOBILE_TO_HIRAGANA)
                    .setZeroQuerySuggestion(true)
                    .setMixedConversion(true)
                    .setUpdateInputModeFromSurroundingText(false)
                    .setAutoPartialSuggestion(true)
                    .setCandidatePageSize(36)
                    .setSpaceOnAlphanumeric(Request.SpaceOnAlphanumeric.SPACE_OR_CONVERT_COMMITTING_COMPOSITION)
                    .setCrossingEdgeBehavior(Request.CrossingEdgeBehavior.COMMIT_WITHOUT_CONSUMING)
                    .setKanaModifierInsensitiveConversion(true)
                    .build();
            eval(Input.newBuilder().setType(Input.CommandType.SET_REQUEST).setRequest(request));

            Output created = eval(Input.newBuilder().setType(Input.CommandType.CREATE_SESSION));
            if (created == null || !created.hasId()) {
                throw new IllegalStateException("Mozc did not create an input session");
            }
            sessionId = created.getId();
            sendSessionCommand(SessionCommand.newBuilder()
                    .setType(SessionCommand.CommandType.SWITCH_COMPOSITION_MODE)
                    .setCompositionMode(CompositionMode.HIRAGANA));
            ready = true;
            Log.i(TAG, "Mozc ready; data version=" + MozcJNI.getDataVersion());
            return true;
        } catch (Throwable error) {
            Log.e(TAG, "Japanese conversion initialization failed", error);
            ready = false;
            return false;
        }
    }

    synchronized boolean isReady() { return ready; }

    synchronized State sendRomaji(String text) {
        if (!ready || text == null || text.isEmpty()) return emptyState();
        KeyEvent.Builder key = KeyEvent.newBuilder();
        if (text.length() == 1 && text.charAt(0) >= 0x20 && text.charAt(0) <= 0x7E) {
            key.setKeyCode(text.charAt(0));
        } else {
            key.setKeyString(text);
        }
        return sendKey(key.build());
    }

    synchronized State sendSpecial(KeyEvent.SpecialKey specialKey) {
        if (!ready) return emptyState();
        return sendKey(KeyEvent.newBuilder().setSpecialKey(specialKey).build());
    }

    synchronized State submit() {
        if (!ready) return emptyState();
        return sendSessionCommand(SessionCommand.newBuilder()
                .setType(SessionCommand.CommandType.SUBMIT));
    }

    synchronized State selectCandidate(int candidateId) {
        if (!ready) return emptyState();
        return sendSessionCommand(SessionCommand.newBuilder()
                .setType(SessionCommand.CommandType.SUBMIT_CANDIDATE)
                .setId(candidateId));
    }

    synchronized State reset() {
        if (!ready) return emptyState();
        return sendSessionCommand(SessionCommand.newBuilder()
                .setType(SessionCommand.CommandType.RESET_CONTEXT));
    }

    synchronized void close() {
        if (!ready || sessionId == 0L) return;
        eval(Input.newBuilder().setType(Input.CommandType.DELETE_SESSION).setId(sessionId));
        sessionId = 0L;
        ready = false;
    }

    private State sendKey(KeyEvent key) {
        Input.Builder input = Input.newBuilder()
                .setType(Input.CommandType.SEND_KEY)
                .setId(sessionId)
                .setKey(key);
        return toState(eval(input));
    }

    private State sendSessionCommand(SessionCommand.Builder command) {
        Input.Builder input = Input.newBuilder()
                .setType(Input.CommandType.SEND_COMMAND)
                .setId(sessionId)
                .setCommand(command.build());
        return toState(eval(input));
    }

    private Output eval(Input.Builder input) {
        try {
            Command command = Command.newBuilder().setInput(input).build();
            byte[] response = MozcJNI.evalCommand(command.toByteArray());
            if (response == null || response.length == 0) return null;
            return Command.parseFrom(response).getOutput();
        } catch (Exception error) {
            Log.e(TAG, "Mozc command failed", error);
            return null;
        }
    }

    private State toState(Output output) {
        if (output == null) return emptyState();
        StringBuilder preedit = new StringBuilder();
        StringBuilder reading = new StringBuilder();
        if (output.hasPreedit()) {
            for (org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Preedit.Segment segment
                    : output.getPreedit().getSegmentList()) {
                preedit.append(segment.getValue());
                reading.append(segment.hasKey() ? segment.getKey() : segment.getValue());
            }
        }

        List<Candidate> candidates = new ArrayList<>();
        if (output.hasCandidateWindow()) {
            for (org.mozc.android.inputmethod.japanese.protobuf.ProtoCandidateWindow.CandidateWindow.Candidate candidate
                    : output.getCandidateWindow().getCandidateList()) {
                if (candidates.size() >= 36) break;
                candidates.add(new Candidate(candidate.getId(), candidate.getValue()));
            }
        }
        String committed = output.hasResult() ? output.getResult().getValue() : "";
        return new State(committed, preedit.toString(), reading.toString(),
                candidates, output.getConsumed());
    }

    private State emptyState() {
        return new State("", "", "", new ArrayList<>(), false);
    }

    private File extractDataFile() throws Exception {
        File target = new File(context.getFilesDir(), "mozc.data");
        if (target.isFile() && target.length() > 1_000_000) return target;
        File temp = new File(context.getFilesDir(), "mozc.data.tmp");
        try (java.io.InputStream input = context.getAssets().open("mozc.data");
             FileOutputStream output = new FileOutputStream(temp)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
        if (!temp.renameTo(target)) {
            try (FileInputStream input = new FileInputStream(temp);
                 FileOutputStream output = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        }
        return target;
    }

    /** A 32-byte Mozc storage key wrapped by Android Keystore AES-GCM. */
    private byte[] getOrCreateProfileKey() {
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (!keyStore.containsAlias(KEY_ALIAS)) {
                KeyGenerator generator = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build());
                generator.generateKey();
            }
            SecretKey wrappingKey = (SecretKey) keyStore.getKey(KEY_ALIAS, null);
            File stored = new File(context.getFilesDir(), KEY_FILE);
            if (stored.isFile()) {
                byte[] payload = readAll(stored);
                if (payload.length > GCM_NONCE_BYTES) {
                    byte[] nonce = new byte[GCM_NONCE_BYTES];
                    System.arraycopy(payload, 0, nonce, 0, nonce.length);
                    byte[] encrypted = new byte[payload.length - nonce.length];
                    System.arraycopy(payload, nonce.length, encrypted, 0, encrypted.length);
                    Cipher decrypt = Cipher.getInstance("AES/GCM/NoPadding");
                    decrypt.init(Cipher.DECRYPT_MODE, wrappingKey, new GCMParameterSpec(128, nonce));
                    byte[] result = decrypt.doFinal(encrypted);
                    if (result.length == PROFILE_KEY_BYTES) return result;
                }
            }
            byte[] raw = new byte[PROFILE_KEY_BYTES];
            new SecureRandom().nextBytes(raw);
            Cipher encrypt = Cipher.getInstance("AES/GCM/NoPadding");
            encrypt.init(Cipher.ENCRYPT_MODE, wrappingKey);
            byte[] nonce = encrypt.getIV();
            byte[] ciphertext = encrypt.doFinal(raw);
            try (FileOutputStream output = new FileOutputStream(stored)) {
                output.write(nonce);
                output.write(ciphertext);
                output.getFD().sync();
            }
            return raw;
        } catch (Exception error) {
            Log.w(TAG, "Could not persist Mozc profile key with Android Keystore; continuing with an ephemeral key", error);
            byte[] raw = new byte[PROFILE_KEY_BYTES];
            new SecureRandom().nextBytes(raw);
            return raw;
        }
    }

    private static byte[] readAll(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[256];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }
}
