package be.geertroekeloos.openhab.thinclient.internal;

/** Settings of the boot server (the bridge Thing). */
public class ServerConfig {
    public String officeAddress = "";
    public int httpPort = 8080;
    public boolean answerUnknown = true;
    public int unknownWait = 60;
    public String leaveAlone = "";
    public String windowsPcs = "";
    public int dhcpPort = 67;
    public int dhcpClientPort = 68;
    public int pxePort = 4011;
    public int tftpPort = 69;
}
