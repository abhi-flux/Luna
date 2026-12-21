#!/data/data/com.termux/files/usr/bin/sh
# Runs automatically after reboot (needs the Termux:Boot app).
# Keeps Termux awake, then starts freellmapi and logs its output.
termux-wake-lock
cd ~/freellmapi || exit 1
npm run dev >> ~/freellmapi.log 2>&1
