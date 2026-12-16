package run.companion.bridge;

import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import java.util.Base64;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSigningInfo;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class BridgeInstallerTest {
    private static final String STRIDE = "run.companion.research";
    private static final String BRIDGE = "run.companion.bridge";
    // Public signing certificate from the verified Stride R&D 0.18 field APK.
    private static final String CERT =
        "MIIC5DCCAcwCAQEwDQYJKoZIhvcNAQELBQAwNzEWMBQGA1UEAwwNQW5kcm9pZCBE" +
        "ZWJ1ZzEQMA4GA1UECgwHQW5kcm9pZDELMAkGA1UEBhMCVVMwIBcNMjYxMjAyMTk1" +
        "MDMxWhgPMjA1NjExMjQxOTUwMzFaMDcxFjAUBgNVBAMMDUFuZHJvaWQgRGVidWcx" +
        "EDAOBgNVBAoMB0FuZHJvaWQxCzAJBgNVBAYTAlVTMIIBIjANBgkqhkiG9w0BAQEF" +
        "AAOCAQ8AMIIBCgKCAQEAxz2+wpv7NtL3udWlDgHigHLNd7oz63bt/5HPbJmyocSw" +
        "4SbyXSqAgYN6jVImZPdl4V/zEFLnc+flzyxJQSAJs97laYswhVTWxM6D0N+IppqV" +
        "ryWdzdR4HBNqr+BuX9nuEaLTd5MG2CtA+xw6xx4eLI8uLlpMV+69HB4uBUpsVbwy" +
        "3qX1r3Ym0KSl/FOjjNwlofiP7mIgba3PpGj4FdCjDZK/JH6iSEVSJeBuAWhs5/mU" +
        "bR0TipN8Ox2/NHYHmthTYPN1ulq/XdPPY4pkvXa3n8sR5+ALhV0Of7+KmN6EUUio" +
        "vRC63uMYvMfJ22xqhnsOSbR1uLkYTbNELNWiqfMgbQIDAQABMA0GCSqGSIb3DQEB" +
        "CwUAA4IBAQCVP6Dm2p83wmygZl6zdE/PzheKt/fdcIg6FQDQQs6wf5TQSadAg0Dk" +
        "MMxQNFVaXCCW4Q/TfMYT92AM+OxbvHfy2T8qWAtOLNozn6V8RF5Ysr91+vXNQTsA" +
        "pV1kypq5+pl+ISxKLO2UoYAxAtydrMH3bCCWHua/uohI5RtqL4ahSbxLjSRVw49u" +
        "NvEIax2UiSOvv0z3XompwgpmUgmaovsew4NAEH6C5T2mN0nncgPmXk5mlenDCfz9" +
        "LO7gTVZlIs6/d1lIDPBGSA5oxGTB/tXKmWRlzzN4J1HsVVHpHtvO2HmLWDbM5o6s" +
        "7APhlmeKvUzIV0tBcS06fpN8ZeMUsruM";

    private static Signature trusted() {
        return new Signature(Base64.getDecoder().decode(CERT));
    }

    private static PackageInfo archive(String pkg, long version, Signature... signers) {
        PackageInfo apk = new PackageInfo();
        apk.packageName = pkg;
        apk.setLongVersionCode(version);
        apk.signingInfo = new SigningInfo();
        ShadowSigningInfo signing = Shadow.extract(apk.signingInfo);
        signing.setSignatures(signers);
        return apk;
    }

    @Test public void recognizesOnlyCompletedReleaseNames() {
        assertEquals(STRIDE, BridgeInstaller.expectedPackage("Stride-RD-0.19.apk"));
        assertEquals(BRIDGE, BridgeInstaller.expectedPackage("Stride-Bridge-1.0.apk"));
        assertNull(BridgeInstaller.expectedPackage("Stride-RD-0.19.apk.partial"));
        assertNull(BridgeInstaller.expectedPackage("other.apk"));
        assertNull(BridgeInstaller.expectedPackage("Stride-RD-latest.apk"));
    }

    @Test public void acceptsNewSignedVersionsForBothTargets() {
        assertTrue(BridgeInstaller.eligible(STRIDE, archive(STRIDE, 19, trusted()), 18L));
        assertTrue(BridgeInstaller.eligible(BRIDGE, archive(BRIDGE, 2, trusted()), 1L));
    }

    @Test public void rejectsEqualAndLowerVersionCodes() {
        PackageInfo apk = archive(STRIDE, 18, trusted());
        assertFalse(BridgeInstaller.eligible(STRIDE, apk, 18L));
        assertFalse(BridgeInstaller.eligible(STRIDE, apk, 19L));
    }

    @Test public void filenameCannotOverrideApkIdentity() {
        assertFalse(BridgeInstaller.eligible(STRIDE, archive("another.app", 19, trusted()), 18L));
        assertFalse(BridgeInstaller.eligible(BRIDGE, archive(STRIDE, 19, trusted()), 1L));
    }

    @Test public void rejectsUntrustedMissingAndAdditionalSigners() {
        Signature other = new Signature(new byte[] { 1, 2, 3 });
        assertFalse(BridgeInstaller.eligible(STRIDE, archive(STRIDE, 19, other), 18L));
        assertFalse(BridgeInstaller.eligible(STRIDE, archive(STRIDE, 19, trusted(), other), 18L));
        PackageInfo unsigned = archive(STRIDE, 19);
        unsigned.signingInfo = null;
        assertFalse(BridgeInstaller.eligible(STRIDE, unsigned, 18L));
    }
}
