package be.geertroekeloos.openhab.thinclient.internal;

/** Settings of one thin client. The names are also the names in the web page and in the settings the PC receives. */
public class ClientConfig {
    public String mac = "";
    public String rdpHost = "";
    public int rdpPort = 3389;
    public String domain = "";
    public String user = "";
    public String password = "";
    public boolean autoLogin = false;
    public String screens = "all";
    public String resolution = "";
    /** Places of the screens, see {@link Layout}; empty = next to each other. */
    public String layout = "";
    public String keyboard = "be";
    public String language = "nl";
    public boolean sound = true;
    public boolean microphone = true;
    public boolean camera = true;
    public boolean usbDrives = true;
    public boolean cardReader = true;
    public boolean clipboard = true;
    public boolean chooseWindows = true;
    public int screenOffMinutes = 5;
    public boolean loginAfterScreenOff = true;
    public int sleepMinutes = 30;
    public String extraOptions = "";
}
