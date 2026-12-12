# Protocol payloads are plain org.json objects; no reflection or serialization is used.
-dontwarn org.json.**

# Task states are persisted by enum name, so R8 must not rename the enum members.
-keepclassmembers enum com.dsh.srbt.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
