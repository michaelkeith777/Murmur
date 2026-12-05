# Murmur

AI dictation keyboard for Android. Tap the mic, talk, tap again: your speech is
transcribed (Whisper), polished by an LLM (fillers removed, punctuation fixed,
"no wait, I meant…" corrections applied) and typed into whatever app you're in.

## Get the APK

**Without a PC (GitHub builds it):**
1. Push this folder to a GitHub repo (branch `main`).
2. The "Build APK" action runs automatically (about 3 minutes).
3. On your phone, open the repo's **Releases** page and download `murmur.apk`
   (`murmur-watch.apk` is the watch version).

**With Android Studio:** open this folder, plug in the phone, press Run.
Or from a terminal: `gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

## First run

1. Open Murmur and tap through the three setup steps (microphone, enable keyboard, switch).
2. Paste an API key. A free Groq key works: https://console.groq.com/keys
3. In any app, switch to the Murmur keyboard (the keyboard icon in the nav bar, or
   long-press space on Gboard), tap the mic and talk.

The keyboard is a full typing keyboard (number row, letters, ?123 symbols, shift with
double-tap caps lock, auto-capitals, double-space for a period) with a big mic button on
the right. ⌨ goes back to your regular keyboard (long-press for the picker), ↶ undoes the
last dictation.

## What's new in 2.4 (Listen mode)
- **Talk back** (🗣): tap, say it in your language, and Murmur says it out loud in theirs on the phone's speaker (even with earbuds in) and adds it to the captions. A pause or Done ends your turn.
- **Fold face-off** (⇆ Show them): with the Fold open, the outside screen shows your words in their language while you read theirs inside. Where the outside screen isn't offered (folded, or the phone doesn't allow it), a big card you can flip toward them.
- **Who's talking**: each voice gets its own colour and label (Voice A, B…), worked out from pitch. A best guess, best with clearly different voices.
- **Name alerts** (🔔): your phone and Galaxy Watch buzz when someone says your name or a word you choose, in any language.
- **Explain that**: tap a line for slang, idioms, tone and the joke.
- **Ask** (❓): ask about the conversation ("what time did they say?"), answered only from what was said.
- **Recap** (📝): a short summary and the action items.
- **Offline mode** (✈): with no signal, Murmur uses the phone's own speech recognition and Google's on-device translator. Download the packs once while online; with them, it also switches to offline by itself when the signal drops and back when it returns. Whisper itself can't run on the phone (its models are hundreds of MB), so offline is a little less accurate.
- Still no audio recorded or saved; text is kept only when you tap Save.

## What's new in 2.3
- **Listen mode** (👂): tap one button and Murmur hears the room through the phone's microphone and shows what people say in your language as big live captions, a sentence or so at a time. AI speech-to-text (Whisper large v3 on Groq) detects the language, or pick it for better accuracy; the AI then translates with the last few lines as context.
- Optional **Read aloud** into your earbuds. On the phone speaker, listening pauses while it reads so it doesn't hear itself.
- Keeps going with the screen off (a notification with Stop). Stops by itself after 10 quiet minutes.
- **Audio is never recorded or saved.** Each piece of speech is sent from memory and dropped. Captions stay on screen only, until you tap Save (a text file in Downloads/Murmur).
- The holographic core (Pilot's look) with lasers from the room's sound into the core. Layout fits the Fold's cover and inner screens.
- Open it from its own "Murmur Listen" icon, the 👂 Listen chip under 文A on the keyboard, or Murmur's settings.

## What's new in 2.2.1

- **Facebook Messenger works.** Messenger draws its chat's name and messages without the usual text views, so Murmur read nothing there and the bar said "open a chat". Murmur now reads any view's text or description, takes "Active 5 minutes ago", "Seen" and the top bar's buttons out, and finds the messages between the top bar and the message box even when the chat's list isn't a standard one.

## What's new in 2.2

- **The whole open chat in English.** Turn translate on in a chat and every message of theirs on screen is translated, not just the newest eight. Scroll up and the older ones translate as they come into view. Each one goes in its place in the thread, showing ⋯ until its English is in.
- **See all of it.** Tap the purple bar to open the whole translated chat (it scrolls), or ↗ for Live Translate. A chat now keeps up to 200 messages.
- **Limits.** Murmur can't change the text inside WhatsApp itself: the English shows on Murmur's bar, its floating bubble and in Live Translate. It can only read what the chat app has on screen, so messages further back need a scroll up to reach them. It needs the chat's name read clearly to file messages under the right person.

## What's new in 2.1

- **Space bar right of the period.** The bottom row is now `?123 🌐 , . space ⏎`, so the space bar sits under your right thumb. In email and web boxes, `@` or `/` and `.com` stay on the row.
- **Fewer miskeys.** Taps are read a little above where your finger lands (fingers hit low), and suggestions weigh how close each tap was to the keys around it.
- **Fix obvious misspellings (optional, off by default).** Turn it on in Murmur → "Fix obvious misspellings". It only fixes a word when it's clearly a typo of a common word (teh → the, becuase → because). Slang, names and capitalized words in mid-sentence are left alone, and backspace right after a fix brings back what you typed.
- **Each chat keeps its language.** With translate on, every chat sends in the language you last used there. Switching chats switches the language, with a short note on the bar. Turning translate off still only affects what you write next.
- **Their language, one tap.** When someone writes to you in a language other than the one you send in, the purple bar offers "tap here to send in X". It never switches by itself; ✕ hides the offer.
- **✍️ Rewrite while translating.** Rewrite (more polite, shorter, more professional) now works with translate on: it rewrites your words, then translates the new version.
- **Recent copies.** When you open an empty box, the strip shows things you copied in the last 30 minutes. One tap pastes; with translate on, it goes through translate like typing.

## What's new in 2.0.1

- **Space bar back under the thumb:** in chats the bottom row is ?123, 🌐, comma, space, period and ⏎ again, with a wider space bar. 1.9.6 put ".com" on every bottom row, which pushed the space bar left.
- **.com where it's needed:** email and web-address boxes show a ".com" key, with "@" or "/" in place of the comma. Anywhere else, hold "." to get ".com".
- **Word suggestions with translate on:** the top bar shows suggestions for the word you're typing, in your language, like it does with translate off. Tapping one puts it in what you're writing, and the box gets the new translation. What you're writing and whether it's in the box now show as the last line of the purple bar.

## What's new in 2.0

Translate is rebuilt around one switch, with no guessing anywhere.

- **One switch, ⇄ on the keyboard (or on the Live Translate screen).** Tap it on and it uses the last language you picked (Spanish the first time). Hold ⇄ for the list of languages; your pick stays until you change it. Tap it off and typing is plain again. Turning it off doesn't change anything already translated.
- **On means every message, every time.** What you type and what you say go through the same step: your words show above the keys, and the app's box only ever holds the translation, swapped in as you go. ✓ means the box is ready to send; ⏳ means the newest words are still being translated. If a translation fails, nothing English goes in the box and ⏎ tries again. Passwords, web addresses, email boxes and search boxes are left as typed.
- **Every reply in English.** Each incoming message is translated with no "already in English" way out, in every chat. 1.9's per-chat on/off and second "send in Spanish" switch are gone.
- **Catch up when you turn it on.** The other person's earlier messages in the open chat (up to 8) are translated too.
- **The newest message is always in view** on the keyboard bar and the Live Translate screen; the bar no longer cuts messages short.

## What's new in 1.9.8

- **The stop button stays on the cover screen.** On a narrow screen like the Fold's cover, the mic sits at the end of the top bar and turns into the stop button while you talk. 1.9.6's 👤 button and paste chip pushed it past the right edge. Now, while you talk, the bar keeps only Cancel, undo and stop; 👤 lives under 📋 (the My info tab) on the cover screen; and the paste chip steps aside whenever it would crowd the mic.

## What's new in 1.9.7

- **Replies in the open chat come back in English.** After he'd sent "Hola", Murmur took any reply that started the same way ("Hola, bien, ¿y tú?", "Hola cómo estás") for his own message and skipped it. Now only his actual messages are skipped.
- **The other person's newest messages are always checked.** Every look at the open chat translates their messages below his last one that aren't in the bar yet, so a reply is caught even if the chat updated in a way Murmur didn't see. While the keyboard is up, it also looks again every few seconds.
- **Messenger and the Messages app** are now read on screen too, not only by notification.
- **Open chat** on the Live Translate screen says what Murmur reads in the chat you have open: how many messages, how many are theirs and yours, and their newest one.

## What's new in 1.9.6

- **Every reply shows in English.** When the translator left a short or mixed Spanish reply as it was ("Sí, mañana", "ok amor"), Murmur now asks again so it comes back in English. Replies already in English still show in the bar, so every message from the other person is there.
- **The same person under two names is one chat.** A notification titled "Elizabeth ❤️" and the chat titled "Elizabeth" (or an unsaved number written two ways) now land in the same chat, so the reply shows in the bar. "Byron" and "Byron's Mom" stay apart.
- **His messages and theirs, in any app.** Murmur tells them apart by which side of the chat they're on, in WhatsApp, Messenger, Google Messages and Samsung Messages, so the other person's reply is never taken for his.
- **Summary notifications** like "2 new messages" with "Elizabeth: ¿Vienes?" are filed under Elizabeth.
- **Last reply** on the Live Translate screen says what happened to the newest reply: translated, already in English, or why it was skipped.
- **👤 My info**: a new button next to 📋 holds your address, email and phone numbers. Type or say one in any box, tap 👤 and "Save what's in the box"; after that, one tap fills it in anywhere. ✎ fixes one, ✕ deletes one. It stays on the phone.
- **.com key** on the bottom row, next to the period.
- **📋 Paste chip**: for three minutes after you copy something, a chip above the keys pastes it with one tap. A verification code is pasted on its own, even from a longer message ("Your code is 482913" pastes 482913); hold the chip to paste the whole text.

## What's new in 1.9.5

- **Each chat keeps its own messages.** The bar above the keys shows only the conversation of
  the chat you have open. 1.9.4 mixed every chat in the app together. When Murmur can't tell
  which chat is open (the chat list, or a chat it can't read yet), the bar shows no messages
  rather than someone else's.
- Sending is unchanged from 1.9.4: one ⇄ switch with the purple SENDING IN SPANISH bar.

## What's new in 1.9.4

- **One switch for Spanish.** ⇄ switches what you send between English and Spanish, and it
  stays exactly as you set it, in every chat, until you tap it again. Murmur no longer tries to
  switch by itself per chat. A big purple "SENDING IN SPANISH" bar shows when it's on.
- **Every reply shows in English.** The bar above the keys shows the latest messages in the app
  you're in, from whichever chat they came from, so a reply never hides in another chat.
- **No more missed replies.** A reply you'd had before ("ok", "sí", "jaja") is translated again,
  two replies that arrive together are both translated, and your own replies in a notification
  aren't taken for theirs.

## What's new in 1.9.3

- **Spanish sticks to your choice.** When Murmur is sure which chat you're in, that chat keeps
  its own setting, so Byron can get Spanish and your boss English. When it can't tell which chat
  is open, it now uses your last ⇄ choice instead of falling back to English.
- **You can see what Murmur decided.** The line above the keys says who you're sending to and in
  which language, or that Murmur can't tell which chat it is. Live Translate's status card shows
  what the keyboard decided and how your last message went out.

## What's new in 1.9.2

- **Sending in Spanish stays on for that chat.** In 1.9 a chat that had sending turned on could
  slip back to English: a message from someone else, or a moment when Murmur couldn't read the
  chat's name, moved the keyboard to another chat with sending off. The keyboard now stays on
  the chat you're typing in until a different chat is actually open.
- **⇄ no longer turns sending off by accident.** Tapping ⇄ in an empty box just says which
  language this chat sends in. Turn it off by holding ⇄ and picking "Off for …", or in Live
  Translate.
- Talking sends in their language straight away. Typed text goes into their language when you
  tap ⇄ before sending.

## What's new in 1.9.1

- **Per-chat translate, fixed.** 1.9 stopped showing their replies in English on the keyboard
  when Murmur couldn't tell which chat was open (replies that came in by notification went to
  that person's chat, but the keyboard looked in an empty one). It now falls back to the chat
  with the latest message in that app, as 1.8 did. Installs over 1.9 or 1.8.3.
- 1.8.3 (build 23) stays available: the same code as 1.8.2, if you'd rather have translate on in
  every chat.

## What's new in 1.9

- **Translate is per chat.** Tap ⇄ in a chat and only that chat sends in their language. Every
  other chat sends what you type, and new chats start off. Murmur switches by itself as you move
  between chats. Picking a language on the keyboard while in a chat turns it on for that chat
  only.
- **The keyboard shows which way this chat sends.** A filled ⇄ES means this chat goes out in
  Spanish, an outlined ⇄EN means as typed, and the strip says "To Byron in Spanish · only this
  chat". Tap ⇄ with nothing typed to turn it off again.
- **Live Translate has the switch for each chat** ("Send my messages in Spanish"), apart from
  "Show their replies in English".
- Samsung Messages and Google Messages chats are told apart by the name at the top of the chat.

## What's new in 1.8.2

- **The floating bubble only shows in your chat app.** It used to stay on top of every app until
  you closed it, so it could sit over buttons in other apps (like YouTube's play button). Now it
  steps aside when you leave the chat app and comes back when you return to that chat.

## What's new in 1.8.1

- **Their replies in the open chat now come back in your language.** 1.8 started over each time
  the chat scrolled, and WhatsApp scrolls every time a reply comes in, so replies were missed.
  Now a reply counts as new when it lands at the bottom of the chat, under messages already
  seen. Your own WhatsApp messages (the ones with ticks) are never translated back.
- **Live Translate shows what's reading replies:** whether the open-chat reader is running,
  whether notifications are read for closed chats, the last chat opened and the last reply
  caught.

## What's new in 1.8

- **Live Translate, linked to every chat.** Texting mode now keeps a thread for each chat
  (WhatsApp, Samsung Messages, Google Messages and more): their messages in your language with
  what they wrote, and what you sent with what you said. It's a screen of its own in the app,
  with its own Live Translate icon, and stays on the phone only, with clear-per-chat and
  clear-all.
- **The open chat's messages stay on the keyboard.** A strip above the keys shows that chat's
  latest messages in your language. Tap it to scroll back through more, ↗ opens the whole chat
  in Live Translate, ✕ hides it until their next message.
- **Open-chat reader.** Replies in the chat you have open (which post no notification) are read
  from the screen, with a fallback for when WhatsApp renames its views.
- **A floating bubble that stays.** With the keyboard closed, a new reply shows at the top of the
  screen until you close it; ▾ More opens the chat's recent messages.
- **One notification per chat** that keeps its latest messages and stays until you tap or clear it.
- **Each chat has its own language and on/off switch.** Pick a language on the keyboard while in a
  chat and it sticks to that chat.
- **Translate is obvious when it's on.** The strip says what's being translated and has an Off
  button, so it's never left on by accident.
- Setup explains Android's "Allow restricted settings" step for apps installed from a file.

## What's new in 1.7.1

- **Replies now come back translated:** Murmur asks for permission to show notifications before anything else, so the English version can actually pop up (on Android 13 and newer that was getting lost). WhatsApp's notifications are read more reliably, and Murmur's own messages are no longer mistaken for replies.
- **Replies in the open chat:** WhatsApp sends no notification for a reply in the chat you have open, so an optional second step lets Murmur see new messages in the open chat (WhatsApp, Google Messages, Samsung Messages, Telegram) and translate them too.
- **Status and test:** settings show whether each part is working and what Murmur last did, and a test button sends you a pretend message in their language.

## What's new in 1.7

- **Texting mode:** text someone who speaks another language. Hold 文A and tap 📨 Texting mode (or use the switch in Murmur's settings). Talk or type in English and it goes out in their language; tap ⇄ to translate what you typed before you send.
- **Replies in your language:** allow Murmur once to read message notifications and every reply in their language shows up translated, as a notification and in the keyboard's top bar. Murmur walks you through it the first time you turn texting mode on. Copying a message also shows it translated.

## What's new in 1.6

- **Conversation mode:** talk back and forth with someone in another language. Hold 文A and tap 💬 Conversation (or open it from Murmur's settings). Each person taps their own button and talks; Murmur shows and reads it out in the other person's language. Their half of the screen is upside down so it reads right across a table (⇅ turns that off).
- Each turn ends by itself when the speaker pauses. **Hands-free** starts listening to the other person as soon as a translation has been read out, so you don't have to tap at all. Tap a language to change it, or ⇄ to swap sides.

## What's new in 1.5

- **Speak to translate:** tap 文A in the top bar and speak in any language; Murmur types it in the language you picked. Hold 文A to choose from 19 languages. The button shows the target (like →ES) while it's on.
- **Space bar cursor:** slide your finger along the space bar to move the cursor one letter at a time.
- **Slide to delete words:** slide left from backspace to select whole words, then lift to delete them. Slide back to cancel.
- **Suggestions, not surprises:** auto-correct no longer changes words by itself. Your word and the best fixes show above the keys; tap one to use it, and Murmur remembers what you pick. You can turn auto-correct back on in settings.

## What's new in 1.4.4

- **Edge to edge on narrow screens:** no side padding, thinner gaps between keys, bigger letters, keys 10% taller by default, and the tone chip shrinks to its emoji. One-handed mode now only applies on wide screens.

## What's new in 1.4.3

- **Fits narrow screens:** on a narrow screen like the Galaxy Z Fold cover screen, the mic and ↶ move into the top bar so the letters use the full width, with slimmer gaps and a shorter number row. It switches by itself when you fold or unfold. Wide screens, like the Fold's inner screen, keep the usual layout.
- **Narrow-screen settings:** a key height slider (80% to 130%) and a switch to hide the number row (digits stay on ?123).

## What's new in 1.4.2

- **↶ feels like a real key:** it acts the instant you touch it, with the same buzz, click and press animation as the letters. Hold it to keep removing words.
- **Sturdier deleting:** backspace and ↶ fall back to plain delete presses in apps that ignore the usual edit calls, and ↶ no longer reaches into a new text box for dictation from an old one.

## What's new in 1.4.1

- **Shortcuts work on space:** type a code like `addr` and press space, and the saved phrase replaces it. Backspace right after brings the code back. Codes can hold numbers, and lines can use `=`, `:`, `->` or just a space.
- **↶ undoes typing too:** with no dictation to take back, it removes the last typed word.

## What's new in 1.4

- **Rewrite button (✍️).** Select text in any app, or select nothing to use the whole message,
  then tap ✍️ and pick Fix grammar, Professional, Casual, Hype, Short & sweet, Kind, Flirty,
  Pirate or Shakespeare. ↶ brings back the original.
- **Clipboard history (📋).** Everything you copy is listed so you can paste it again later.
  📌 keeps a clip; Clear removes the rest. The history stays on the phone and skips passwords
  and anything an app marks as sensitive. It can be turned off in the app.
- **Shortcuts.** Add lines like `myemail = you@example.com` in the app. Type the code on the
  keyboard and the phrase shows above the keys; tap it to type it. Codes are never autocorrected.
- **Themes and one-handed mode.** 📋 → Look: Midnight, Pure black, Ocean, Forest, Sunset and
  Light, plus a one-handed layout for either thumb.

## What's new in 1.3

- **Faster keys.** Letters go in the instant your finger touches the key, not when it lifts.
  Every finger is tracked on its own, so fast two-thumb typing doesn't drop or double letters,
  and a tap that lands in the gap between keys goes to the nearest one. A bubble shows the
  letter you hit, with a light buzz (and an optional click sound).
- **Autocorrect** with a suggestion strip above the keys. Typos are fixed when you hit space
  or punctuation ("teh" → "the", "dont" → "don't", "im" → "I'm"). Backspace right after a fix
  puts back what you typed, and Murmur leaves that word alone from then on. Tap the quoted
  word in the strip to keep exactly what you typed. Your vocabulary words and learned names
  are never "fixed".
- **Swipe typing.** Slide across the letters without lifting; a trail follows your finger and
  the word goes in when you let go. Other guesses show in the strip; tap one to swap it in.
  Backspace removes a swiped word in one go.
- No typing help in password, email and web address fields.
- Settings → Typing has switches for autocorrect, swipe, vibration and key sound.

## What's new in 1.2

- **Tone chip** (top left of the keyboard): Auto, Professional, Casual, Hype, Short & sweet,
  Pirate, Shakespeare, Flirty, Kind. Tap to pick, hold to flip Professional ↔ Casual.
  The mic and enter key take the tone's colour.
- **Smart cleanup**: fillers and stutters removed, grammar fixed, written in the chosen tone.
- **Voice commands**: right after dictating, tap the mic and say "make that shorter",
  "translate that to Spanish", "make it more professional", "add some emojis" or
  "scratch that". Start with "Murmur," for anything else. Select text to edit that instead.
- **Learns you**: when you fix a name or term Murmur typed, it remembers the fix and spells
  it right next time. It also keeps a few of your recent dictations so cleanup sounds like
  you. Select a word and tap the message above the keys to add it to your word list.
  Everything learned is on the phone and can be edited or cleared in the app.
- **More accurate by default**: the full `whisper-large-v3` model (1.1 used the faster
  turbo model; 1.2 switches anyone still on it), and your phone's language instead of
  auto-detect.

## One-tap dictation (phone)

Tap one button while typing in any app: Murmur opens already listening, types what you
said, then hands back to your regular keyboard.

1. In Murmur, tap **Optional: turn on the one-tap dictation button**.
2. Under Installed apps, turn on Murmur and choose the floating Accessibility button as
   its shortcut. If the switch is greyed out: Murmur's App info → ⋮ → Allow restricted settings.
3. Tap the floating button whenever a text field is open.

Side key instead: set the side key (double press → Open app) to **Murmur Dictate**.
Murmur uses the accessibility service only to switch keyboards; it does not read the screen.

## Watch (Wear OS)

`murmur-watch.apk` is the same keyboard for a round watch: mic, undo, backspace, send.
Watches can't install an APK by tapping it, so it is pushed from a PC once:

1. Watch: Settings → About watch → Software information → tap **Software version** 7 times.
2. Watch: Settings → Developer options → turn on **ADB debugging** and **Wireless debugging**
   (watch and PC on the same Wi-Fi).
3. PC: download Android "platform-tools" from developer.android.com, unzip, open a terminal there.
4. Watch: Wireless debugging → **Pair new device**. On the PC, using the address and code shown:
   `adb pair 192.168.x.x:PAIRPORT`
5. Back on the main Wireless debugging screen, use the address shown there:
   `adb connect 192.168.x.x:PORT`
6. `adb install murmur-watch.apk`
7. Send your API key so you don't have to type it on the watch:
   `adb shell am start -n com.zelvari.murmur.wear/com.zelvari.murmur.MainActivity -e api_key gsk_YOURKEY`
8. Watch: open Murmur and tap **Allow microphone**, **Turn on keyboard**, **Use Murmur**.
9. Turn ADB debugging back off to save battery.

Other settings can be sent the same way with `-e vocab "…"`, `-e style "…"`, `-e language en`,
`-e llm_model …`, `-e stt_model …`, `-e base_url …`.

## Settings

- **Smart cleanup**: turn off to get the raw transcript (a tone other than Auto still rewrites).
- **Tone**: same setting as the keyboard's tone chip.
- **Voice commands**, **Learn from my fixes**, **Learn how I write**, **Clear what Murmur learned**.
- **Style instructions**: free text passed to the cleanup model.
- **Names and words**: custom vocabulary so product names and jargon are spelled right.
- **Start listening when the keyboard opens** + **Switch back after inserting**:
  together these make it a one-tap flow from your regular keyboard.
- **Advanced**: any OpenAI-compatible API works; change the base URL and model names.
  Defaults: `https://api.groq.com/openai/v1`, `whisper-large-v3`, `openai/gpt-oss-120b`.

## Privacy

Audio goes straight from the phone to the API you configure and is deleted from the
phone after each dictation. The API key is stored in the app's private storage.
The microphone is only open while the red stop button is showing.

## Code map

- `shared/java`: code used by both apps
  - `MurmurIME.java`: the keyboard (recording, state, inserting text)
  - `AiClient.java`: transcription + cleanup HTTP calls and the cleanup prompt
  - `Prefs.java`: settings keys and defaults
- `app/`: phone app (`MainActivity` setup and settings, `MurmurAccessService` and
  `DictateActivity` for one-tap dictation, phone keyboard layout)
- `wear/`: watch app (`MainActivity` setup, round keyboard layout)
- `murmur.jks`: signing key used for every build so updates install over the old app.
  Anyone with this file can sign an APK that updates Murmur, so only install builds from this repo.

## Credits

The English word list behind autocorrect and swipe is built from word counts in
[hermitdave/FrequencyWords](https://github.com/hermitdave/FrequencyWords) (OpenSubtitles 2018),
licensed CC BY-SA 4.0. `tools/make_words.py` rebuilds it.
