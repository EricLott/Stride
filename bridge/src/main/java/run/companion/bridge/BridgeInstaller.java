package run.companion.bridge;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class BridgeInstaller {
    static final String STRIDE = "run.companion.research";
    static final String BRIDGE = "run.companion.bridge";
    static final String PIN = "4ed6621d55a671ee508f61da486be81991ab925d0f275b39d48bde64dd970b33";
    private static final Pattern RELEASE = Pattern.compile("Stride-(RD|Bridge)-[0-9]+(?:\\.[0-9]+)*\\.apk");
    private static final long MAX_APK = 128L * 1024 * 1024;
    private static final int MAX_RELEASES = 64;
    private static final long GENTLE_TIMEOUT_MS = 60L * 60 * 1000;

    private BridgeInstaller() {}

    static String expectedPackage(String fileName) {
        if (fileName == null) return null;
        Matcher release = RELEASE.matcher(fileName);
        if (!release.matches()) return null;
        return release.group(1).equals("RD") ? STRIDE : BRIDGE;
    }

    private static boolean supported(String id) {
        return STRIDE.equals(id) || BRIDGE.equals(id);
    }

    static boolean eligible(String expectedPackage, PackageInfo archive, long installedVersion) {
        return supported(expectedPackage) && archive != null && expectedPackage.equals(archive.packageName)
                && archive.getLongVersionCode() > installedVersion && trustedSigner(archive);
    }

    private static boolean trustedSigner(PackageInfo info) {
        if (info.signingInfo == null) return false;
        Signature[] signers = info.signingInfo.getApkContentsSigners();
        if (signers == null || signers.length != 1) return false;
        byte[] digest = sha256(signers[0].toByteArray());
        for (int i = 0; i < digest.length; i++) {
            int expected = Integer.parseInt(PIN.substring(i * 2, i * 2 + 2), 16);
            if ((digest[i] & 255) != expected) return false;
        }
        return true;
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static boolean hasActiveSession(Context context) {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo session : installer.getMySessions()) {
            if (!supported(session.getAppPackageName())) continue;
            if (session.isCommitted() || (session.isSealed() && !expiredConstraintWait(session))) return true;
        }
        return false;
    }

    // A process death can lose the framework's in-process constraint listener. After the
    // deadline allow a later scan to replace that sealed, still-uncommitted session.
    private static boolean expiredConstraintWait(PackageInstaller.SessionInfo session) {
        return session.getCreatedMillis() > 0 && System.currentTimeMillis() - session.getCreatedMillis()
                > GENTLE_TIMEOUT_MS + 15L * 60 * 1000;
    }

    private static long installedVersion(PackageManager pm, String id) {
        try {
            PackageInfo installed = pm.getPackageInfo(id, PackageManager.GET_SIGNING_CERTIFICATES);
            // A different signing key means this installer cannot safely update this package.
            return trustedSigner(installed) ? installed.getLongVersionCode() : Long.MAX_VALUE;
        } catch (PackageManager.NameNotFoundException missing) {
            return -1;
        }
    }

    // All scans run on the bridge worker. The fixed scratch files also recover after process death.
    static String scanAndInstall(Context context, Uri tree, boolean allowCommit) throws Exception {
        return scanAndInstall(context, tree, () -> allowCommit);
    }

    static synchronized String scanAndInstall(Context context, Uri tree, BooleanSupplier allowCommit) throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInstaller installer = pm.getPackageInstaller();
        if (hasActiveSession(context)) return "Android is processing an update. Check for an approval notification.";
        for (PackageInstaller.SessionInfo session : installer.getMySessions()) {
            if (!session.isCommitted() && (!session.isSealed() || expiredConstraintWait(session))
                    && supported(session.getAppPackageName())) {
                installer.abandonSession(session.getSessionId());
            }
        }
        File scratch = new File(context.getCacheDir(), "bridge-incoming.apk");
        File chosen = new File(context.getCacheDir(), "bridge-verified.apk");
        Files.deleteIfExists(chosen.toPath());
        try {
            String[] columns = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE,
                    Document.COLUMN_LAST_MODIFIED, Document.COLUMN_MIME_TYPE};
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            SharedPreferences cache = context.getSharedPreferences("verified-releases", Context.MODE_PRIVATE);
            long strideVersion = installedVersion(pm, STRIDE);
            long bridgeVersion = installedVersion(pm, BRIDGE);
            PackageInfo best = null;
            int releases = 0;
            int rejected = 0;
            try (Cursor files = context.getContentResolver().query(children, columns, null, null, null)) {
                if (files == null) throw new IOException("Could not read the selected folder.");
                while (files.moveToNext()) {
                    if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                    String expected = expectedPackage(files.getString(1));
                    if (expected == null || Document.MIME_TYPE_DIR.equals(files.getString(4))) continue;
                    if (++releases > MAX_RELEASES) throw new IOException("Move older releases out of the update folder.");
                    long size = files.isNull(2) ? -1 : files.getLong(2);
                    if (size > MAX_APK) { rejected++; continue; }
                    long modified = files.getLong(3);
                    long installed = STRIDE.equals(expected) ? strideVersion : bridgeVersion;
                    Uri source = DocumentsContract.buildDocumentUriUsingTree(tree, files.getString(0));
                    String cacheKey = Base64.encodeToString(sha256((expected + ":" + source).getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
                    String metadata = modified + ":" + size + ":";
                    String known = cache.getString(cacheKey, "");
                    // Metadata may only suppress work for an already installed version. It never authorizes installation.
                    if (modified > 0 && size > 0 && known.startsWith(metadata)
                            && Long.parseLong(known.substring(metadata.length())) <= installed) continue;
                    try (InputStream input = context.getContentResolver().openInputStream(source);
                         OutputStream output = new FileOutputStream(scratch)) {
                        if (input == null) throw new IOException("Could not open the incoming APK.");
                        copyApk(input, output);
                    } catch (TooLargeApk ignored) {
                        rejected++;
                        continue;
                    }
                    if (size >= 0 && scratch.length() != size) { rejected++; continue; }
                    PackageInfo archive = pm.getPackageArchiveInfo(scratch.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
                    if (!eligible(expected, archive, -1)) { rejected++; continue; }
                    long version = archive.getLongVersionCode();
                    if (size > 0 && modified > 0) cache.edit().putString(cacheKey, metadata + version).apply();
                    if (version <= installed) continue;
                    // Install the newest Stride build first, then update the bridge on the next scan.
                    if (best != null && (best.packageName.equals(expected) ? best.getLongVersionCode() >= version
                            : STRIDE.equals(best.packageName))) continue;
                    Files.move(scratch.toPath(), chosen.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    best = archive;
                }
            }
            if (best == null) return rejected == 0 ? "No newer signed releases found."
                    : "No eligible update. Ignored " + rejected + " invalid or untrusted APK(s).";
            String label = (STRIDE.equals(best.packageName) ? "Stride R&D " : "Stride Bridge ") + best.versionName;
            if (!allowCommit.getAsBoolean()) return label + " is ready.";
            if (!pm.canRequestPackageInstalls()) return "Allow Stride Bridge to install apps in Android Settings.";
            return commit(context, best.packageName, chosen, allowCommit)
                    ? "Submitted " + label + " to Android." : label + " is ready.";
        } finally {
            Files.deleteIfExists(scratch.toPath());
            Files.deleteIfExists(chosen.toPath());
        }
    }

    private static void copyApk(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            total += read;
            if (total > MAX_APK) throw new TooLargeApk();
            output.write(buffer, 0, read);
        }
    }

    private static final class TooLargeApk extends IOException {}

    private static boolean commit(Context context, String packageId, File apk, BooleanSupplier allowCommit) throws Exception {
        PackageManager pm = context.getPackageManager();
        PackageInstaller installer = pm.getPackageInstaller();
        boolean managed = false;
        try {
            managed = context.getPackageName().equals(pm.getInstallSourceInfo(packageId).getInstallingPackageName());
        } catch (PackageManager.NameNotFoundException firstInstall) {
            // The Android installer prompts on a new install.
        }
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(packageId);
        params.setSize(apk.length());
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        if (!allowCommit.getAsBoolean()) return false;
        int id = installer.createSession(params);
        boolean submitted = false;
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream input = new FileInputStream(apk);
                 OutputStream output = session.openWrite("base.apk", 0, apk.length())) {
                copyApk(input, output);
                session.fsync(output);
            }
            Intent callback = new Intent(context, BridgeResult.class).putExtra("bridge_package", packageId);
            PendingIntent result = PendingIntent.getBroadcast(context, id, callback,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            if (!allowCommit.getAsBoolean()) return false;
            if (Build.VERSION.SDK_INT >= 34 && managed) {
                installer.commitSessionAfterInstallConstraintsAreMet(id, result.getIntentSender(),
                        PackageInstaller.InstallConstraints.GENTLE_UPDATE, GENTLE_TIMEOUT_MS);
            } else {
                session.commit(result.getIntentSender());
            }
            submitted = true;
            return true;
        } finally {
            if (!submitted) installer.abandonSession(id);
        }
    }
}
