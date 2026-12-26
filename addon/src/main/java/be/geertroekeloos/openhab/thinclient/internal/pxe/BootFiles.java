package be.geertroekeloos.openhab.thinclient.internal.pxe;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/** The small network-boot programs (iPXE 2.0, signed for Secure Boot) that travel inside the add-on. */
public final class BootFiles {
    public static final String UEFI = "snponly-shim.efi";
    public static final String BIOS = "undionly.kpxe";
    private static final Map<String, String> FILES = Map.of(UEFI, "shimx64.efi", "snponly.efi", "snponly.efi", BIOS,
            BIOS);

    private BootFiles() {
    }

    /** Only the names above exist; anything else (also a path) is null. */
    public static byte[] read(String name) throws IOException {
        String resource = FILES.get(name);
        if (resource == null) {
            return null;
        }
        try (InputStream in = BootFiles.class.getResourceAsStream("/boot/" + resource)) {
            return in == null ? null : in.readAllBytes();
        }
    }
}
