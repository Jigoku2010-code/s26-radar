# Shizuku UserService is instantiated reflectively inside the Shizuku server process.
-keep class dev.a23.perflab.privileged.ShellUserService { *; }
-keep class rikka.shizuku.** { *; }
