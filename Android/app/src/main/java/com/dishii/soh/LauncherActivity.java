package com.dishii.soh;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Lanceur affiché au démarrage, en paysage. Il lance MainActivity (SDLActivity) pour jouer,
 * importe une ROM N64 (.z64 / .n64 / .v64), règle les paramètres graphiques et les contrôles tactiles.
 */
public class LauncherActivity extends Activity {

    /** Chemin absolu d'une ROM déjà copiée au format z64, transmis à MainActivity pour l'extraction. */
    public static final String EXTRA_ROM_PATH = "com.dishii.soh.extra.ROM_PATH";

    private static final int REQUEST_IMPORT_ROM = 4101;
    private static final int REQUEST_MANAGE_STORAGE = 4102;
    private static final int REQUEST_LEGACY_STORAGE = 4103;

    private static final String PREFS = "com.dishii.soh.prefs";
    private static final String PREF_DATA_ROOT = "dataRootPath";
    private static final String PREF_TOUCH_DISABLED = "touchControlsDisabled";
    private static final String PREF_TOUCH_OPACITY = "touchControlsOpacity";
    private static final int TOUCH_OPACITY_MIN = 20;

    private static final String CONFIG_FILE = "shipofharkinian.json";
    private static final String ROM_NAME = "OOT.z64";
    private static final String ARCHIVE_O2R = "oot.o2r";
    private static final String ARCHIVE_OTR = "oot.otr";

    private static final int[] FPS_VALUES = {30, 60, 120};
    private static final int[] HEIGHT_VALUES = {240, 480, 720, 1080};
    private static final String[] HEIGHT_LABELS = {"Original (240p)", "480p", "720p", "1080p"};
    // Identifiants Ship::WindowBackend : à vérifier dans libultraship (submodule absent du dépôt cloné).
    private static final int BACKEND_OPENGL_ID = 0;
    private static final int BACKEND_VULKAN_ID = 1;

    // Magic numbers N64 : z64 (big-endian), v64 (octets inversés par paire), n64 (mots inversés)
    private static final int FORMAT_Z64 = 0;
    private static final int FORMAT_V64 = 1;
    private static final int FORMAT_N64 = 2;

    private SharedPreferences prefs;
    private Button playButton;
    private Button importButton;
    private TextView statusText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        buildUi();
        refreshState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshState();
    }

    // ------------------------------------------------------------------ UI

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(0xFF101418);
        root.setPadding(dp(24), dp(16), dp(24), dp(16));

        TextView title = new TextView(this);
        title.setText("Ship of Harkinian");
        title.setTextSize(28);
        title.setTextColor(0xFFFFFFFF);
        title.setGravity(Gravity.CENTER);
        root.addView(title, wrapParams(0, 0, 0, dp(20)));

        playButton = makeButton("Jouer", v -> onPlay());
        importButton = makeButton("Importer une ROM", v -> onImportRom());
        Button graphicsButton = makeButton("Paramètres graphiques", v -> showGraphicsDialog());
        Button touchButton = makeButton("Contrôles tactiles", v -> showTouchDialog());

        root.addView(playButton, buttonParams());
        root.addView(importButton, buttonParams());
        root.addView(graphicsButton, buttonParams());
        root.addView(touchButton, buttonParams());

        statusText = new TextView(this);
        statusText.setTextColor(0xFFB0B8C0);
        statusText.setTextSize(14);
        statusText.setGravity(Gravity.CENTER);
        root.addView(statusText, wrapParams(0, dp(20), 0, 0));

        setContentView(root);
    }

    private Button makeButton(String text, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setOnClickListener(listener);
        return button;
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(6), 0, dp(6));
        return params;
    }

    private LinearLayout.LayoutParams wrapParams(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(left, top, right, bottom);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Active « Jouer » uniquement si l'archive du jeu est extraite. */
    private void refreshState() {
        File root = getDataRootFolder();
        boolean extracted = new File(root, ARCHIVE_O2R).isFile() || new File(root, ARCHIVE_OTR).isFile();
        playButton.setEnabled(extracted);
        if (extracted) {
            statusText.setText("Archive du jeu détectée.\nDossier : " + root.getAbsolutePath());
        } else {
            statusText.setText("Aucune archive extraite. Importez votre ROM pour commencer.\nDossier : "
                    + root.getAbsolutePath());
        }
    }

    private void setBusy(boolean busy) {
        importButton.setEnabled(!busy);
        playButton.setEnabled(!busy && isExtracted());
    }

    private boolean isExtracted() {
        File root = getDataRootFolder();
        return new File(root, ARCHIVE_O2R).isFile() || new File(root, ARCHIVE_OTR).isFile();
    }

    // ------------------------------------------------------------------ Jouer

    private void onPlay() {
        if (!hasStorageAccess()) {
            requestStorageAccess();
            return;
        }
        startActivity(new Intent(this, MainActivity.class));
    }

    // ------------------------------------------------------------------ Importer une ROM

    private void onImportRom() {
        if (!hasStorageAccess()) {
            requestStorageAccess();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQUEST_IMPORT_ROM);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_IMPORT_ROM && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importRom(data.getData());
        } else if (requestCode == REQUEST_MANAGE_STORAGE) {
            refreshState();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_LEGACY_STORAGE) {
            refreshState();
        }
    }

    private void importRom(Uri uri) {
        String name = displayName(uri);
        if (name != null && !hasRomExtension(name)) {
            Toast.makeText(this, "Format non pris en charge : .z64, .n64 ou .v64 attendu", Toast.LENGTH_LONG).show();
            return;
        }

        setBusy(true);
        statusText.setText("Import et conversion de la ROM en cours…");

        File root = getDataRootFolder();
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                File rom = convertRomToZ64(uri, root);
                runOnUiThread(() -> {
                    Toast.makeText(this, "ROM importée, extraction au démarrage du jeu", Toast.LENGTH_SHORT).show();
                    Intent intent = new Intent(this, MainActivity.class);
                    intent.putExtra(EXTRA_ROM_PATH, rom.getAbsolutePath());
                    startActivity(intent);
                    setBusy(false);
                    refreshState();
                });
            } catch (IOException | IllegalArgumentException e) {
                runOnUiThread(() -> {
                    Toast.makeText(this, "Import impossible : " + e.getMessage(), Toast.LENGTH_LONG).show();
                    setBusy(false);
                    refreshState();
                });
            }
        });
    }

    /**
     * Lit la ROM depuis le content provider, détecte son format N64, la convertit en z64
     * (big-endian) puis la place dans le dossier de données sous le nom OOT.z64.
     */
    private File convertRomToZ64(Uri uri, File root) throws IOException {
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("impossible de créer " + root.getAbsolutePath());
        }

        File tmp = new File(root, ROM_NAME + ".part");
        try (InputStream raw = getContentResolver().openInputStream(uri)) {
            if (raw == null) {
                throw new IOException("fichier illisible");
            }
            PushbackInputStream in = new PushbackInputStream(raw, 4);
            byte[] head = new byte[4];
            if (readChunk(in, head) < 4) {
                throw new IllegalArgumentException("fichier trop petit");
            }
            int format = detectFormat(head);
            in.unread(head);

            try (OutputStream out = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[64 * 1024]; // multiple de 4
                int read;
                while ((read = readChunk(in, buffer)) > 0) {
                    convertInPlace(buffer, read, format);
                    out.write(buffer, 0, read);
                }
            }
        }

        if (!hasZ64Magic(tmp)) {
            tmp.delete();
            throw new IllegalArgumentException("ROM N64 invalide");
        }

        File dest = new File(root, ROM_NAME);
        if (dest.exists() && !dest.delete()) {
            throw new IOException("impossible de remplacer l'ancienne ROM");
        }
        if (!tmp.renameTo(dest)) {
            throw new IOException("impossible de finaliser la ROM");
        }
        return dest;
    }

    private static int detectFormat(byte[] head) {
        if (head[0] == (byte) 0x80 && head[1] == (byte) 0x37 && head[2] == (byte) 0x12 && head[3] == (byte) 0x40) {
            return FORMAT_Z64;
        }
        if (head[0] == (byte) 0x37 && head[1] == (byte) 0x80 && head[2] == (byte) 0x40 && head[3] == (byte) 0x12) {
            return FORMAT_V64;
        }
        if (head[0] == (byte) 0x40 && head[1] == (byte) 0x12 && head[2] == (byte) 0x37 && head[3] == (byte) 0x80) {
            return FORMAT_N64;
        }
        throw new IllegalArgumentException("ce fichier n'est pas une ROM N64");
    }

    private static void convertInPlace(byte[] b, int len, int format) {
        if (format == FORMAT_V64) {
            for (int i = 0; i + 1 < len; i += 2) {
                byte t = b[i];
                b[i] = b[i + 1];
                b[i + 1] = t;
            }
        } else if (format == FORMAT_N64) {
            for (int i = 0; i + 3 < len; i += 4) {
                byte t = b[i];
                b[i] = b[i + 3];
                b[i + 3] = t;
                t = b[i + 1];
                b[i + 1] = b[i + 2];
                b[i + 2] = t;
            }
        }
    }

    private boolean hasZ64Magic(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] head = new byte[4];
            return readChunk(in, head) == 4 && detectFormatSafe(head) == FORMAT_Z64;
        }
    }

    private static int detectFormatSafe(byte[] head) {
        try {
            return detectFormat(head);
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }

    private static int readChunk(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int r = in.read(buf, total, buf.length - total);
            if (r < 0) {
                break;
            }
            total += r;
        }
        return total;
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) {
                    return cursor.getString(index);
                }
            }
        } catch (RuntimeException e) {
            // nom indisponible : on tente l'import quand même
        }
        return null;
    }

    private static boolean hasRomExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".z64") || lower.endsWith(".n64") || lower.endsWith(".v64");
    }

    // ------------------------------------------------------------------ Accès au stockage

    private File getDataRootFolder() {
        String configured = prefs.getString(PREF_DATA_ROOT, null);
        if (configured == null || configured.isEmpty()) {
            return new File(Environment.getExternalStorageDirectory(), "SOH");
        }
        return new File(configured);
    }

    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void requestStorageAccess() {
        Toast.makeText(this, "Accès au stockage requis pour le dossier SOH", Toast.LENGTH_LONG).show();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQUEST_MANAGE_STORAGE);
        } else {
            requestPermissions(new String[]{
                    android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_LEGACY_STORAGE);
        }
    }

    // ------------------------------------------------------------------ Paramètres graphiques

    private void showGraphicsDialog() {
        JSONObject config = loadConfig();
        JSONObject cvars = config.optJSONObject("CVars");
        if (cvars == null) {
            cvars = new JSONObject();
        }
        JSONObject window = config.optJSONObject("Window");
        JSONObject backend = window == null ? null : window.optJSONObject("Backend");
        int currentBackend = backend == null ? BACKEND_OPENGL_ID : backend.optInt("Id", BACKEND_OPENGL_ID);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        TextView fpsLabel = new TextView(this);
        fpsLabel.setText("FPS");
        Spinner fpsSpinner = new Spinner(this);
        fpsSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"30 FPS", "60 FPS", "120 FPS"}));
        fpsSpinner.setSelection(indexOf(FPS_VALUES, cvars.optInt("gInterpolationFPS", 30)));

        TextView heightLabel = new TextView(this);
        heightLabel.setText("Résolution verticale");
        Spinner heightSpinner = new Spinner(this);
        heightSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, HEIGHT_LABELS));
        heightSpinner.setSelection(indexOf(HEIGHT_VALUES, cvars.optInt("gAdvancedResolution.VerticalPixelCount", 720)));

        CheckBox ratio = new CheckBox(this);
        ratio.setText("Format 16:9");
        ratio.setChecked(cvars.optInt("gAdvancedResolution.AspectRatioX", 0) == 16);

        TextView backendLabel = new TextView(this);
        backendLabel.setText("API graphique");
        Spinner backendSpinner = new Spinner(this);
        backendSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"OpenGL", "Vulkan"}));
        backendSpinner.setSelection(currentBackend == BACKEND_VULKAN_ID ? 1 : 0);

        box.addView(fpsLabel);
        box.addView(fpsSpinner);
        box.addView(heightLabel);
        box.addView(heightSpinner);
        box.addView(ratio);
        box.addView(backendLabel);
        box.addView(backendSpinner);

        new AlertDialog.Builder(this)
                .setTitle("Paramètres graphiques")
                .setView(box)
                .setPositiveButton("Enregistrer", (dialog, which) -> {
                    int backendId = backendSpinner.getSelectedItemPosition() == 1
                            ? BACKEND_VULKAN_ID : BACKEND_OPENGL_ID;
                    saveGraphics(FPS_VALUES[fpsSpinner.getSelectedItemPosition()],
                            HEIGHT_VALUES[heightSpinner.getSelectedItemPosition()],
                            ratio.isChecked(), backendId);
                })
                .setNegativeButton("Annuler", null)
                .show();
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) {
                return i;
            }
        }
        return 0;
    }

    private void saveGraphics(int fps, int height, boolean ratio169, int backendId) {
        try {
            JSONObject config = loadConfig();
            JSONObject cvars = getOrCreate(config, "CVars");
            cvars.put("gInterpolationFPS", fps);
            cvars.put("gAdvancedResolution.Enabled", true);
            cvars.put("gAdvancedResolution.VerticalResolutionToggle", true);
            cvars.put("gAdvancedResolution.VerticalPixelCount", height);
            if (ratio169) {
                cvars.put("gAdvancedResolution.AspectRatioX", 16);
                cvars.put("gAdvancedResolution.AspectRatioY", 9);
            } else {
                cvars.remove("gAdvancedResolution.AspectRatioX");
                cvars.remove("gAdvancedResolution.AspectRatioY");
            }
            JSONObject window = getOrCreate(config, "Window");
            JSONObject backend = getOrCreate(window, "Backend");
            backend.put("Id", backendId);

            writeConfig(config);
            Toast.makeText(this, "Paramètres graphiques enregistrés", Toast.LENGTH_SHORT).show();
        } catch (JSONException | IOException e) {
            Toast.makeText(this, "Enregistrement impossible : " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static JSONObject getOrCreate(JSONObject parent, String key) throws JSONException {
        JSONObject child = parent.optJSONObject(key);
        if (child == null) {
            child = new JSONObject();
            parent.put(key, child);
        }
        return child;
    }

    private JSONObject loadConfig() {
        File file = new File(getDataRootFolder(), CONFIG_FILE);
        if (!file.isFile()) {
            return new JSONObject();
        }
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                bytes.write(buffer, 0, read);
            }
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            // fichier absent ou corrompu : on repart d'une configuration vide
            return new JSONObject();
        }
    }

    private void writeConfig(JSONObject config) throws IOException, JSONException {
        File root = getDataRootFolder();
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("dossier SOH inaccessible");
        }
        byte[] data = config.toString(2).getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = new FileOutputStream(new File(root, CONFIG_FILE))) {
            out.write(data);
        }
    }

    // ------------------------------------------------------------------ Contrôles tactiles

    private void showTouchDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        Switch enabled = new Switch(this);
        enabled.setText("Contrôles tactiles activés");
        enabled.setChecked(!prefs.getBoolean(PREF_TOUCH_DISABLED, false));

        TextView opacityLabel = new TextView(this);
        int initialOpacity = prefs.getInt(PREF_TOUCH_OPACITY, 100);
        opacityLabel.setText("Opacité : " + initialOpacity + " %");

        SeekBar opacity = new SeekBar(this);
        opacity.setMax(100 - TOUCH_OPACITY_MIN);
        opacity.setProgress(Math.max(0, Math.min(100 - TOUCH_OPACITY_MIN, initialOpacity - TOUCH_OPACITY_MIN)));
        opacity.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                opacityLabel.setText("Opacité : " + (progress + TOUCH_OPACITY_MIN) + " %");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });

        box.addView(enabled);
        box.addView(opacityLabel);
        box.addView(opacity);

        new AlertDialog.Builder(this)
                .setTitle("Contrôles tactiles")
                .setView(box)
                .setPositiveButton("Enregistrer", (dialog, which) -> {
                    prefs.edit()
                            .putBoolean(PREF_TOUCH_DISABLED, !enabled.isChecked())
                            .putInt(PREF_TOUCH_OPACITY, opacity.getProgress() + TOUCH_OPACITY_MIN)
                            .apply();
                    Toast.makeText(this, "Contrôles tactiles mis à jour", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Annuler", null)
                .show();
    }
}
