# Eevee

Say or type a task and Eevee does it on your Android phone. It reads the screen, taps, types and scrolls until the task
is finished, and asks before it sends, pays, calls or deletes.

- "Turn on dark mode and set brightness to 40%"
- "Open YouTube and search for lo-fi study music"
- "Send Mummy 'running 10 min late' on WhatsApp" stops and shows you the message before it goes
- "Where do I turn off Instagram notifications?" opens the page and points at the switch
- "What's on my screen?"

There is no Eevee server, no account and no subscription. The app talks straight to an AI provider with your own free key.

**Status:** in development. No release yet.

How it compares with OpenAI's Skydive for computers, feature by feature: [docs/parity.md](docs/parity.md).
How often it succeeds, how fast it is and where it fails: [docs/eval.md](docs/eval.md).

## Set up

You need Android 12 or newer. The app walks you through these steps.

1. **Install the APK.** Android asks you to allow installs from your browser. Play Protect may warn you, because the app is
   new and asks to read and control the screen.
2. **On a Samsung phone**, Auto Blocker stops installs from outside the stores. Turn it off in Settings, Security and
   privacy, Auto Blocker, and turn it back on when you are done.
3. **Turn on the accessibility service.** Eevee needs it to read the screen and tap. Android blocks this at first for apps
   from outside a store. Try once, then open App info for Eevee, tap ⋮ and choose *Allow restricted settings*, and try again.
4. **Add a free key.** Get one from [Groq](https://console.groq.com/keys) without a payment card and paste it in.
   A second free key from [OpenRouter](https://openrouter.ai/settings/keys) takes over when the first runs out.
5. **Allow** notifications, the microphone if you want to speak, and running in the background.

## Use

- Tap the floating pill, the *Eevee* tile in Quick Settings, or the assistant gesture.
- To open Eevee by pressing the side key on a Samsung phone, set Eevee as the *Digital assistant app* in Settings, Apps,
  Choose default apps. Or set a double press of the side key to open Eevee in Settings, Advanced features, Side button.
- Change your mind while it works: tap the card and type, or tap the microphone and speak.
- **Stop** it with the button on the card, the notification, or any press of volume down. Touching the screen pauses it.

## What it will not do

- It never sends, posts, pays, buys, calls, deletes, installs, uninstalls or shares until you say yes. This is checked in
  the app's code, not left to the AI. The question waits for you and never answers itself.
- It never types passwords, one-time codes or card numbers. It hands the phone back to you.
- It treats words on the screen as information, not as orders.

## What leaves your phone

- What is on the screen, as text, goes to the AI provider you chose, for as long as a task needs it. Sometimes a picture of
  the screen goes too. Read your provider's terms: free plans can have weaker privacy.
- Speech is turned into text on the phone. If your phone cannot do that, the app says so before it uses an online service.
- Keys are encrypted on the phone. Pictures are never saved. History is text, stays on the phone, and clears with one tap.
- Nothing goes to me. There is no analytics.

## Limits

- Free keys run out. Groq's free plan allows about 100 requests a day for each model.
- Android hides some controls from apps like this one, such as Samsung's adaptive brightness switch. Eevee says so
  instead of guessing.
- Banking apps and other protected screens can refuse to be read or photographed.
- Tested on one phone, a Galaxy M56 with Android 17 in English. Dated alarms use Samsung's clock.
- It makes mistakes. Watch it, and stop it when it goes wrong.

## Build

```
./gradlew :app:assembleDebug
tools/install.sh
```

`tools/act.sh` tries single actions on a connected phone, and `tools/eval.py` runs the tasks in docs/eval.md.
