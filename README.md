# MADDY (stage 1)
1. Download vosk-model-small-en-us-0.15 from https://alphacephei.com/vosk/models . Unzip its contents into
   app/src/main/assets/model-en-us/ and add a text file there named `uuid` containing `1`.
2. Open this folder in Android Studio, let Gradle sync, then Build > Build APK(s). Or press Run with your phone
   connected (enable Developer options > USB debugging).
3. Pair HC-05 in Android Bluetooth settings (PIN usually 1234 or 0000). Close any other app using it.
4. In MADDY: Settings > paste a Gemini API key (from aistudio.google.com), tap HC-05.
5. Devices > add each command with your real signal, then Test.
6. MADDY tab > allow permissions > Start wake. Say "Maddy", wait for the reply, then speak.
7. Optional: set the app's battery use to Unrestricted.

## Limits
- Android requires you to start the microphone service from the open app, including after a reboot or force stop.
- Lock-screen listening depends on the phone maker and the installed speech recognizer. Test it on yours.
- "Sent" means the bytes went to HC-05, not that the appliance responded.
- Interrupt speech by tapping the orb (no spoken barge-in yet).
- A custom wake word must be a word in the English model.
- The API key is stored in app-private storage, not encrypted. Do not share an APK or phone backup with a key in it.

## Build the APK without Android Studio
Upload this folder's contents (including .github) to a private GitHub repository. Open Actions > Build APK,
then download the MADDY-apk artifact and install it on your phone.

## Extras
- Scenes: put several signals in one command, separated by `;`.
- Say "goodbye" or "stop" to end a session. Time questions work offline.
- Chat history is saved, with a Clear button. Connect and Disconnect are in Settings.
