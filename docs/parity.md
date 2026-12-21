# Eevee and Skydive, feature by feature

What OpenAI says Skydive does on a computer, and where Eevee stands on Android. The Skydive column comes from
[OpenAI's announcement](https://openai.com/index/meet-skydive/) and its
[help page](https://help.openai.com/articles/20001745), read on 22 December 2026.

"Tested" means it was seen working on a Galaxy M56. "Built" means the code is there but has not been checked on a phone.

| # | Skydive | Eevee | State |
|---|---|---|---|
| 1 | Type a task | Pill, app and keyboard | Tested |
| 2 | Speak a task | Speech is turned into text on the phone | Tested with recorded speech played into the recogniser, not with a live voice |
| 3 | Switch between voice and typing | Buttons on the card, also while it works | Built |
| 4 | New instructions while it works | Type or say a change and it carries on from there | Tested by typing: "no, show me the stopwatch tab instead" took over mid-task. Speaking a change is built, not tested |
| 5 | Starts before you finish speaking | Opens the app you named while you are still talking | Tested with recorded speech |
| 6 | Mute, or stop listening | Cancel, or type instead | Built |
| 7 | Sees the screen all the time | Reads the controls before each step, with a picture when that is not enough | Tested, without the picture |
| 8 | Clicks, types and moves through any app | Taps, types, scrolls, swipes, sliders, long press, calendars | Tested |
| 9 | Works across several apps | Moves between apps and carries what it found along | Tested: worked out 37 × 48 in Calculator, then searched the web for the result |
| 10 | Shows where to click, with circles and notes | Outlines the control with a note | Tested on the brightness slider and the ringtone setting |
| 11 | Several marks, and clearing them | Numbered marks that go when you tap or carry on | Built |
| 12 | Answers in text on the screen | Card, and aloud for spoken tasks | Tested |
| 13 | Follow-up requests, such as "turn it on for me" | Remembers the last exchange for five minutes, and "Do it for me" on a guidance card | Tested by voice: "Where do I change the brightness?", then "Turn it down to thirty percent" |
| 14 | Asks when something is unclear | Question card, buttons for contacts and days | Tested |
| 15 | Pauses before sending or deleting | Always waits for a yes, never a timer | Tested on WhatsApp: the card waited, "No" sent nothing |
| 16 | You take over by moving the mouse | Touch the screen and it pauses | Tested, paused after 56 ms |
| 17 | Stop button and shortcut | Pill, notification, volume down | Tested, each stopped well within 1 s |
| 18 | Action speed: deliberate, balanced, fast | The same three | Built |
| 19 | Custom instructions | Standing wishes | Built |
| 20 | Shortcut to start | Quick Settings tile, assistant app, pill | Tested, except the side key itself |
| 21 | Shows usage | Requests per provider in the last 24 hours | Tested, and it matches what Groq reports |

Eevee also does things Skydive does not list: it repeats finished tasks without AI, keeps a history, and reads replies aloud.

## Not possible, or worse, on Android

- Skydive gets live video of the screen. Android gives an app like this the list of controls and single pictures.
- Android hides some controls from apps that are not accessibility tools, such as Samsung's adaptive brightness switch.
- Banking and other protected apps can block pictures of their screens.
