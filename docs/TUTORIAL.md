# Lisu Ngo on Android — the full tutorial

Lisu Ngo translates English into Lisu (Fraser script) on your own phone. The model runs
entirely on the device: no account, no server, nothing leaves the phone unless you
deliberately send a correction to the editors.

This page walks through every screen. All screenshots were taken on the release build
(`dev.siga.lisuapp`) running on a Pixel-style emulator at 1080 × 2400.

---

## 1. What you need

| | |
|---|---|
| Android version | 8.0 (API 26) or newer |
| Chip | 64-bit ARM (arm64) — the usual chip in modern phones |
| Download | `app-release.apk`, 665,353,640 bytes (~635 MB) |
| Extra space used on install | ~573 MB, unpacked on first launch |
| Network | Not needed for translation. Optional for one correction submission |

The published build is at
[Releases → android-2026.1202.1746](https://github.com/Gwasi/lisu-ngo-app/releases/tag/android-2026.1202.1746)
and its SHA-256 is
`29d979be6d036c99f59badbeb0ff4b0d1c8aad9d9d87119544ca7462537ef428`.

---

## 2. Installing

1. Download `app-release.apk` from the release page above.
2. Open the file. Android asks to allow installs from this app once
   ("Unknown sources" / "Install unknown apps"). Allow it, then press **Install**.
3. Do **not** keep an older build installed over this one. If a different signing key was
   used before, the install fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE` — uninstall the
   old Lisu Ngo first, then install.
4. The app icon and the launcher label read **Lisu Ngo**.

From a computer with `adb` you can also install directly:

```bash
adb install -r app-release.apk
```

---

## 3. First launch

The weights travel inside the APK. On the first launch they are copied into the app's own
storage and then loaded; you get the chat screen while that happens, and Settings shows how
long the load took.

![First screen: a new chat, nothing typed yet, three starter verses](screenshots/01-first-run.png)

The bar at the bottom is where you type. The field is labelled **English** because the app
only takes English in and gives Lisu out. Three verses are offered so you can try a real
sentence without typing anything.

---

## 4. Translating English → Lisu

Type a sentence and press the round send button, or tap one of the three starter verses
(their accessibility label is "Send this line").

![Composing a sentence, send button lit blue](screenshots/04-compose.png)

While the model works, the answer slot shows a grey **thinking** bubble. One message in, one
answer out — a second message is queued only after the first answer finishes.

![thinking bubble while the model generates](screenshots/02-thinking.png)

When it is done, the Lisu answer appears in its own bubble, with a line of numbers under it
and a **Correct this translation!** link.

![An English bubble, the Lisu answer, the timing line](screenshots/03-first-answer.png)

Keep going and the chat grows into a transcript. Everything below stays on the phone.

![Two question-and-answer pairs in one chat](screenshots/05-conversation.png)

### The numbers under an answer

`3.14 s · beam 4 · 44 tok/s` means: that answer took 3.14 seconds, the search kept four
candidate endings at a time, and it produced 44 tokens per second. Beam 4 is fixed; there is
no setting to change it, so the numbers describe the answer you are looking at and nothing
else. The small three-line icon under each bubble copies that bubble to the clipboard.

---

## 5. Correcting a translation

Tap **Correct this translation!** under any answer. The sheet shows the English that was
asked, the answer the model gave, and an editable copy of that answer.

![The correction sheet](screenshots/06-correction-sheet.png)

The **Your correct Lisu** field is dark with white Lisu text, and it is the only field in the
app that refuses the phone's normal keyboard: it would autocomplete and rewrite Lisu letters
into Latin ones. Instead it carries its own keyboard.

![The in-app Lisu keyboard, opened by "Show Lisu keyboard"](screenshots/07-lisu-keyboard.png)

* **Show Lisu keyboard / Hide Lisu keyboard** toggles the panel; the field works either way.
* Rows are digits and `-`, then the Lisu letters, then shift, then space and
  `, . : ? !` and the two tie bars.
* **shift** changes the letter forms the same way a phone keyboard does.
* Backspace removes one letter. Nothing autocorrects, so what you type is what is sent.

![Keyboard hidden again](screenshots/08-keyboard-hidden.png)

### Your name

The **Your name** field is plain English, so it uses the phone's keyboard as usual.

![Typing the contributor name with the phone keyboard](screenshots/09-correction-name.png)

It is optional. The first time you send a correction the name is stored on the phone and
filled in for every correction after; you can edit it in Settings or forget it there.

The line at the bottom is not decoration:

> Every suggestion goes to the editors. Nothing reaches the dictionary until they accept it.

Pressing **Send** stores your name first, then posts the pair to the editors' review queue. If
the network fails you keep what you typed and the sheet shows the reason — no dictionary entry
changes either way. **Close** discards the edit.

---

## 6. Reading a printed page

The camera icon in the top bar ("Read a page") opens the scanner.

The first time, Android asks for the camera:

![The camera permission prompt](screenshots/14-camera-permission.png)

**While using the app** is enough. If you deny it, the page still works through your photo
library and tells you how to turn the camera back on:

![Camera denied: the page explains that the photo library still works](screenshots/15-camera-blocked.png)

Two ways in:

* **Take photo** — point the camera at a page of English so the frame is full and steady,
  then press it. The status line changes to *Reading the page…*.
* **Photo library** — the system photo picker opens. Pick one photo.

![Choosing the page photo in the system picker](screenshots/16-photo-picker.png)

Whatever the reader finds is inserted into the chat as your message, so you can see it, and
the answer comes straight after it.

![The English text that was read from the page](screenshots/17-page-read.png)
![The Lisu answer for that page](screenshots/18-page-translated.png)

If nothing could be read, the screen says so and tells you to hold the page flat and fill the
frame; nothing is added to the chat.

---

## 7. Your chats

The list icon at the left of the top bar ("Chats") opens the drawer.

![Chats drawer with one chat, its message count and time](screenshots/19-chat-list.png)

* Each row is the first sentence of that chat, its message count, and when it was last used.
* The page icon starts a **New chat**.
* The tick icon is **Select chats** — pick several and delete them together.
* The × closes the drawer.

Chats are written to the phone as you go, so they survive a restart. The newest 200 messages
of each chat are kept.

---

## 8. Settings

The gear icon opens Settings. **Done** closes it.

### Appearance

![Appearance, with the model facts below](screenshots/10-settings-appearance.png)

Five themes, remembered between launches:

| Theme | What it does |
|---|---|
| Classic | no palette of its own: takes the phone's light or dark colours, blue for you, pale grey for Lisu |
| Solid | dark slate background, pale Lisu bubble, and an opaque typing panel instead of a blurred one |
| Book style | paper colours and serif letterforms — the only theme that changes the letterforms |
| Colorful | purple for you, green for Lisu, orange accents |
| Grey | pale grey background, white Lisu bubble, charcoal bubble for you |

![Book style](screenshots/12-theme-book.png)
![Colorful](screenshots/13-theme-colorful.png)

### Model

![Model facts, chats, corrections and about](screenshots/11-settings-model.png)

* **Build** — which fine-tuned checkpoint the APK carries
  (`checkpoints_words_r35/best`).
* **Weights on disk** — 573 MB.
* **Loaded in** — how long the graphs took to open on this phone.
* **Compute device** / **Precision** — what ran them and at what precision.
* **Search** — beam 4, 900 tokens, no-repeat 12, penalty 1.00, shown so you know what every
  timing line means; they are not editable.
* The note under it is the privacy promise: *Generation is on this device. Nothing is sent
  anywhere.*

### Chats

Counts, how much history each answer reads back, and **Delete all chats**, which asks first.

### Corrections

The saved contributor name, editable here, plus **Forget the saved name**. If no correction has
been sent from this phone yet, it says so.

### About

Developer: Gwa Si.

---

## 9. Lisu letters

The Lisu (Fraser) letters come from Android's own system font (Noto Sans Lisu), which ships
with Android 8 and later, so there is no font to install. If a device shows empty boxes where
the letters should be, that device's system font lacks the Fraser block.

---

## 10. Privacy and licence

* Translation, chat history, the scanned text and your edits stay in the app's private storage.
* The only outbound request is a correction you press **Send** on, which goes to the editors'
  review queue with your name.
* The model weights are a fine-tune of `google/byt5-small`, released under Apache-2.0. The
  licence text and a NOTICE file ship inside the APK
  (`assets/model/LICENSE-Apache-2.0.txt`, `assets/model/NOTICE.txt`) and in this repository
  (`LICENSE`, `NOTICE.txt`). Apache-2.0 grants no rights in Google's names or marks, so this
  app is not "Google ByT5".

---

## 11. Troubleshooting

| What you see | What to do |
|---|---|
| Install refused | Allow installs from this app, or uninstall the older build first (different signing key). |
| First launch sits on the empty chat for a while | It is unpacking 573 MB of weights. Give it a minute; Settings shows **Loaded in** when done. |
| Settings says **Not loaded yet.** or the chat warns "The model is not loaded, so nothing was generated." | The weights did not open. Free up space (the app needs ~1.2 GB total: the APK plus the unpacked copy) and relaunch. |
| Answers take much longer than the emulator | Phone chips vary. The timing line under each answer is the honest number for that answer. |
| Empty boxes instead of Lisu letters | That device's system font lacks the Fraser block. |
| The camera preview is black | Emulators have no real camera, and some phones fail to open it; **Photo library** still works. |
| "Nothing could be read from that photo" | Fill the frame with the page, keep the text upright and sharp, and try again. |
| A correction shows a red warning | The network dropped. Your name and your edit are kept — press Send again. |
| A chat's history seems short | Only the newest 200 messages per chat are kept, and each answer reads back a short history window. |

---

## 12. Building it yourself

The repository is the Android project (`app` is the UI, `lisukit` is the translation engine,
shared with the iOS app). See [README.md](../README.md) for the Gradle commands, the ONNX
export step, and the release signing setup.
