package be.geertroekeloos.openhab.thinclient.internal.pxe;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/**
 * The small network-boot programs (iPXE 2.0) that travel inside the add-on: signed for Secure Boot, and for Macs, which
 * have no Secure Boot, the plain ones.
 */
public final class BootFiles {
    public static final String UEFI = "snponly-shim.efi";
    public static final String BIOS = "undionly.kpxe";
    /** For Macs: the first uses the Mac's own network driver, the second brings its own. Which one works differs per model. */
    public static final List<String> MAC = List.of("mac.efi", "mac-2.efi");
    private static final Map<String, String> FILES = Map.of(UEFI, "shimx64.efi", "snponly.efi", "snponly.efi", BIOS,
            BIOS, MAC.get(0), MAC.get(0), MAC.get(1), MAC.get(1));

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
