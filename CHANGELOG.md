# Changelog

Each release has one section, newest first. `scripts/release.sh` takes the section of the version in `VERSION` as the
release notes on GitHub, and the in-app updater shows them. Write what changes for the user, in short lines.
Beta builds have no section: their notes are the commit subjects (`docs/RELEASES.md`).

## 4.2.4

- Code blocks in a chat have no box: a strip in the accent color marks them, the text wraps, and the copy button is beside it.
- Antigravity: a subagent that the agent stopped no longer shows as working for hours, and the output of its commands is in their steps, not in messages.
- Antigravity: the usage in a chat goes on while a long turn works, and a tap on it brings the new numbers by itself.
- An agent that delegates sees the accounts of each agent with their limits (`mtty-delegate accounts`) and can pick one for the run (`--account`).
- Steps have no pills any more: the kind is a quiet word, and the end of the row has the spinner, then the check or the X.
- Several pictures in a message fill the width of the chat, in line with the cards.
- Steps have no Skip, no Run Again and no menu any more. Copy is in the opened step. The end of a background command has the same mark at the right.
- "Cannot load image" is gone for older screenshots of a long chat and for `file://` pictures.
- Claude Code, pi and Oh My Pi can show a live plan too, as Antigravity, Codex and OpenCode do.
- The plan of an agent moves: a finished step gets its check, a bar fills and the count rolls.
- Stop shows at once that it was heard, and when delegated subagents still work it asks if they stop too.
- A tap on a picture opens it full screen again after a switch to another chat. The viewer also has the pictures that an agent read, and the page of a subagent has a viewer of its own.
- A move to another agent keeps the model, effort and permission mode that you last used with that agent. A picked permission mode shows at once.
- Agents know that they can install an APK on this phone themselves.

## 4.2.3

- The app icon is white and bolder on black, everywhere.
- Voice mode says when the agent needs you: it reads a question with its choices, which you can answer by voice, and says what the agent wants to do when it asks for your OK. That one stays a tap.
- A noise or a cough no longer ends the reply: the voice waits a moment and goes on.
- The voice no longer stops inside names and numbers like "main.ts" or "3.5".
- Speech to text knows the names of your project, its branch and the files the agent just touched.
- Voice mode tells the agent if its voice is female or male, so it says "zmieniłam" or "zmieniłem" to fit.

## 4.2.2

- The voice speaks 14 more languages: Arabic, Dutch, Finnish, French, German, Hindi, Italian, Japanese, Korean, Norwegian, Polish, Portuguese, Spanish and Swedish, with 123 new voices. Pick the language in Settings, Voice, Voice, on the phone and on the PC. Each download is 75 MB. These models by Gradium are for non-commercial use (CC BY-NC 4.0).

## 4.2.1

- The More button of the side menu no longer stands alone in a row of its own when the second shortcut row is empty.
- The side menu has Search and New Chat at the top: tap the search icon and the field opens. Only the tools are at the bottom, and the marks of servers and the PC are gone from the top.
- TinyASR now hears English too, in place of Parakeet: one engine for all languages, and the voice download is 100 MB, not 204. It knows names like Claude and OpenCode. After the update, download the speech model once more; the old one goes away by itself. On the PC, English comes once more too.
- A step that runs shows once, in its row: no spinner next to its label, and no second bar at the top of the chat.
- An open step shows only what ran and what came back, a long script in 12 lines. The changed files are in one place: under the last reply of the turn.
- Send, Voice mode, the buttons inside voice mode and the ones at the bottom of the side menu are plain icons, with no ring around them.
- The Stop button is easier to see: a bigger red square, with no ring.
- The model in the message box has no outline, and the effort is a word next to it. A long model name is cut, the effort is not. The effort rings are gone.
- The context of a chat is under its title, like "300k/1M".
- Usage and its ring show only limits, the cache and the cost: put first what the ring shows (Customize). The RAM of the phone is at the top of Servers.
- Outlines are lighter in every theme (darker in the light one), so cards, buttons and fields stand apart.
- Icons that only name a row, a menu item or a list are gray. Your accent color is for what runs, what you picked, links and main actions.
- OpenCode works also when another Linux system on the phone uses its port (mtty beside another build). Then its list shows the real models, not an old one.
- After a restart or an update of the app a chat shows its model, effort, permission mode, context and limits at once, not only after the next reply.
- Chats get the title that their agent gives them, as soon as it sets it, also Claude Code. Until then the chat is called "New Chat", not by your first message. For Claude Code this is one small request more in each new chat.
- "Thinking for 2 min" no longer shows in red as if something broke. Red under a working chat now means a real problem.
- When the engine of mtty stops, the app notices at once and starts it again. It took up to 15 seconds, and a message sent in that time could fail.
- A chat opens right where you left it, with no jumps, and one that you left at its end shows the newest message at once, with no scroll.
- No "Sent" and check under each of your messages: only what is on its way, waits or failed says so.
- Usage in the side menu is a plain icon. It opens the limits of all accounts, with Usage Stats at the top.
- Settings, Look: no Reply Speed and no Effort Badge. The speed stays at 1.4, and the effort always shows.
- When an agent refuses the model that you picked, the chat says so and names the model it runs on.
- A new chat shows its own time, not that of another chat in the same folder.
- Delete a chat from History: hold it, Delete Chat (on a PC: a right click). Hermes, Antigravity, Cursor, Grok and DeepSeek can keep a copy of their own.
- The menu of a closed chat opens each time you hold it, also after the list has changed.
- Slash commands show also in a new chat, before the first message.
- Scheduled Chats: a clock and a calendar in the look of the app, and Save at the top as in the other forms.
- Agents and Check & Logs: an agent that is not signed in has no green check and is no problem either.
- One look for all: search fields, sliders, form fields, effort levels, dates and names. Each setting has an icon of its own, terminals are called "Terminal 2", and Usage Stats has no gradient.
- Settings, Voice: no big Phonon banner, Play Voice and Test Microphone are plain rows, and all icons stand in one line.
- Tried with Claude Code and OpenCode. Codex, Antigravity, Oh My Pi and pi were not tried with this version.

## 4.2.0

- An open chat no longer stands still for good after the link to Ubuntu dropped for a moment: new messages show again by themselves.
- The effort picker shows for Claude Code also before it has saved its own list of models, and that first list has the current models.
- Voice mode says which microphone it really uses, also on Automatic, with an icon for the phone or a headset.
- A new voice: Phonon by Gradium, with 42 English voices to pick from in Settings, Voice, on the phone and on the PC. It starts to speak at once. It takes the place of Doosha: download it once (65 MB), dictation works without it.
- Voice mode is one thin line that follows the tones of the voice, so each sound has a shape of its own: hills rise out of it, in white for you and in the accent color for the voice. It also shows by itself that the agent thinks or that the models load. All buttons are in one row below it, and the microphone is an icon: tap it for the names.
- The voice no longer stops for a second between two sentences, on the phone and on the PC.
- After an app update, agents that could no longer run commands ("/usr/bin/bash: no such file") and new chats that vanished at once: on some phones programs of the old version lived on. mtty ends them and opens your chats again (#9).
- Check mtty says "Offline" only when really nothing answers, not when GitHub is slow, and asks Antigravity itself before it says "not signed in" (#9).
- A calmer look: buttons and pills have no fill, a line and an icon show what they do. Yellow (your accent color) runs, green is done or starts, red stops. The spinner turns into the check or the cross, and no word repeats what a mark says. Icons, switches and picks use your accent color.
- An open chat shows a live timer (`00:42`, `1:02:05`) in the color of its state. A closed one shows the hour today (`13:18`), then the date (`30/12`, or `30/12/25` in another year), in quiet gray.
- At the top of the chat menu a laptop shows while your PC is connected, and a server icon counts the servers that run. A tap opens them.
- The chat menu has the heads Active and History, and its shortcuts are round icons.
- Your own messages sit in an outlined bubble in your accent color, with no fill and plain words. Settings, Look has separate switches for bubbles on your messages and on agent replies (both outlined, with no fill; plain Markdown when off).
- The folder picker of a new chat has a search bar on top that also finds new projects, and a single row for New and Clone (with the GitHub logo).
- New home screen widgets in the look of the app. The chats widget changes with its size: one line, a small square, your chats, or the chats with your servers, with New Chat and Voice. The scripts widget is a grid of buttons, and each shows how its last run went.
- A chat bubble no longer goes away when the screen locks while it is open. It stayed away until the agent was done. And a chat that you open in the app floats again when you leave.
- mtty Remote: voice mode and dictation on your PC. The microphone, the speech models and the voice run in the browser of the PC, the phone gets only text. The first use downloads the models (about 100 MB). The microphone needs the https address. Settings, Voice on the page has the language, the microphone, the noise filter, the volume, how long it waits and a test; the gear in voice mode has them too.
- The speech models stay loaded for 10 minutes after the last use: the next start is fast.
- Dictation goes on after a pause, in every language: it stops when you tap the microphone or send, or after a minute with no words. What you type meanwhile stays, and a long message scrolls with the words (#8).
- mtty Remote: a chat closed on the phone or in another tab also closes on the PC, and a page whose link died connects again by itself.
- mtty Remote: drag the edge of the chat list, or of the usage, terminal, subagents or changed files beside a chat. Each keeps its width, a double click resets it.

## 4.1.0

mtty Remote, the page for your PC, is made new: it looks and moves like the app, and it uses the whole screen.

mtty Remote
- On a wide screen the changed files, the subagents, the usage or a terminal stand beside the chat.
- The motion of the app: the text you type, the message box, chats, menus and icons.
- Usage, Servers, Keys and Settings are there, each laid out for a PC. You can add, edit and remove servers.
- Keys: type or paste a key on the PC, or copy one to it. A secret value goes to the PC only after your fingerprint or PIN on the phone.
- Settings: the look, the chats, the agent tools, Claude Code and Antigravity. The phone asks you before a PC takes a protection away.
- The phone and the PC share the look, the pinned chats and the names of chats.
- Steps, tasks and subagents show how long they run. Skip a step or run it again.
- "Continue with…", rename, Mark as Read, "@" for files and agents, and drafts that survive a reload.
- Keyboard shortcuts: "?" lists them. The tab gets a mark when a chat needs you, and a sound if you turn it on.
- Pair with a QR code: the page shows it, the phone scans it and asks who wants in. Android asks for the camera then, and at the first photo from the message box.
- With Tailscale, type `mtty/` in your browser. If you paired on that short address before, pair once more.

Agents
- The shield shows the permission modes that each agent really has, with its own names, also hidden ones such as YOLO. mtty remembers your pick for each agent. Only the modes of OpenCode were tried in chats; the others come from the agents' own lists.
- An agent that works longer than a minute for Claude Code shows in the chat again. Its card stayed empty.
- Hermes installs also right after the setup, while mtty still adds packages to Ubuntu.

Fixed
- mtty Remote: an approval that took the place of another could show the words of the one before.
- mtty Remote: an image opens in full screen where you are. The chat jumped to its start.
- mtty Remote: a new message was lost when the phone was not connected.
- The changes of a file over 400 lines show only what changed. The whole file showed as removed.
- Dialogs and the cards for approvals, questions and keys are one box, with no boxes inside.
- Usage says how you compare to an even rate only when you are ahead of it.

## 4.0.0

I am really proud of this whole project. It is amazing to me what it has become, and I have learned so much while making it. Thank you to everyone who tried mtty and found it useful!

Highlights
- Keys: agents use your tokens, logins and SSH keys without seeing them.
- MCP & Skills: add a server or a skill once, for all your agents.
- Rewind the files, the chat, or both, and undo single changes.
- Several accounts for almost every agent.
- Speak in more than 70 languages, offline.
- mtty Remote is encrypted, has a short address and pairs with a QR code.
- Pick files with @, share what an agent made, and skip a command that hangs.
- A bar that slides between your pages, and dialogs right where you tap.

New
- Keys: every service and Linux key has a fitting icon and a clear name (including SSH hosts, Android keystores, rclone remotes, Cloudflare Wrangler, `.dev.vars`, Python keyring, webhooks, and more CLI logins).
- mtty Remote: the files a turn changed stand under its last reply, and Review Changes steps through them to keep or undo each change.
- A command that changes files (a script, `sed`, a formatter) shows the lines it added and removed, and each file with its diff.
- Backup to Google Drive: you sign in with a free Google key of your own, and a guide shows how to get it. Google blocks the shared one ("Error 403: rate_limit_exceeded").
- New phone: the first page restores a backup, with Ubuntu, your files and your programs.
- The bottom bar slides: swipe a page to go to the next one, with your finger. It is there on every main page, also on terminals. Swipe the bar for another set of shortcuts.
- Settings, Navigation: choose where a swipe to the right opens the side menu (anywhere, left half or left edge) and how light the swipe is.
- Settings, Navigation: put the shortcuts of the bar and of the side menu in your order, add sets, and turn on a second row in the menu.
- Keys (Settings, Keys): keep tokens, logins, SSH keys, app signing and other key files in mtty, encrypted. Agents use them without seeing them: mtty gives a key to one command and hides it in the output. SSH keys never leave the app.
- Keys for web services such as GitHub, OpenAI or Cloudflare do not even enter Linux: the command gets a placeholder, and mtty puts the real key into the request, only for that service.
- Import keys from Bitwarden, 1Password, KeePass or a CSV file: you pick which. Export them as a Bitwarden file.
- "Ask Each Time" shows you the command before it gets the key. Keys that are in Linux are listed, and you can copy them in.
- An agent can ask for a key: you type it into a card, and it stays out of the chat. A key that you paste into a message is noticed before it is saved or sent.
- Settings, Agent tools: turn off what agents may use (clipboard, location, other agents, app control, servers and more), and read what they are told. pi and Oh My Pi can use the phone too.
- Voice mode is black, your words stand above it as you talk, and you can change the microphone and open the settings from it. The volume is a slim line, and you can type the number. Settings, Voice lets you try the voice and the microphone.
- Effort is a ring in the message box, and its levels come from the agent itself, for each model, also for providers that you added. A new chat shows the level it will start with. Its colors are yours: Settings, Look, Effort Colors.
- Agents say if you are signed in. When a chat fails because you are not, every agent has a Sign In button.
- Scheduled chats pick the project, the agent, the model and the effort from lists. New Chat has a folder browser.
- Cleanup finds empty folders and files and old temp files, and shows them before it deletes them.
- Settings, Terminal: a live preview, text size, lock zoom, blinking cursor, scroll-back lines, keep the screen on, vibrate on bell, and the shell.
- Tap the title of a terminal for its actions: search, copy all, clear screen, text size and close.
- Settings, Update Ubuntu: see which packages have an update, and install them.
- mtty Remote (was: mtty on your PC) has a short address, https://mtty.local:7777, and one with no port when Tailscale runs. It is encrypted now, also on your Wi-Fi: the browser warns once, because mtty makes its own certificate. Paired a PC on a Wi-Fi that you do not trust? Remove it and pair it again. It shows your usage.
- mtty Remote follows the app: the message box is at the bottom, with the same words and the effort ring. On a touch screen the keyboard stays down until you tap, and lists stay open when it hides.
- Skills can be removed. The setup guide shows voice mode, mtty Remote and the look, and which permissions are needed.
- MCP & Skills (Settings, Agents): add a server or a skill once and pick which agents get it. What your agents have already is there.
- Type @ and a part of a name in the message box to pick a file of the project.
- Under "3 files changed" a tap opens a file, and each has a share button.
- A command step has Run Again in its menu. One that hangs gets a Skip button: the agent goes on without it.
- mtty Remote pairs with a QR code.
- Your own providers can speak the Anthropic format, and Groq, OpenRouter, Mistral, DeepSeek, Ollama and LM Studio fill in their address.
- An agent that works for another agent starts no subagents of its own. Settings, Agent tools, Subagents in Delegates allows it.
- Rewind takes back the files, the chat, or both. The old chat stays in History.
- Review Changes (Settings, Look, off at first): keep or undo each change of an agent, or all of a file.
- Several accounts for Codex, OpenCode, Antigravity, pi, Oh My Pi, Grok and Hermes, with "Switch to ..." in the menu of a chat.
- When the phone runs short of RAM, the Servers page and the chat show your biggest server with a Stop button.
- Speak in more than 70 languages, or let mtty find the language: Settings, Voice, Language. Each pack is a download of about 35 MB and works offline (TinyASR of Telegram). The voice that answers still speaks English.
- The keys of your own providers moved into Settings, Keys, encrypted. A backup with a password has them; without one a switch puts them in as plain text.

Changed
- Linux: looking up files is up to 6 times faster in deep folders.
- Linux: the engine has a new name, sidepod (it was fastroot). Your Linux system and your backups stay as they are. Its variables are `POD_...` now; the old `FR_...` names still work when you set them.
- Linux: everyday commands (`cat`, `ls`, `sort` and more) start up to 3 times faster.
- Backup: about 3 times faster. The small backup leaves out settings of your projects that hold a key.
- Side menu: the agents have their colors in History too, and today's times stand out.
- Small moving marks slow down when you do not touch the screen: less load while a long command runs.
- Terminal: up to 18 times less work for each key, and a faster search.
- About, reports and logs show the version, the commit and the day of the build.
- Each open chat always says its state in one colored word: Needs you, Working, Done, Failed or Ready.
- Tap the title of a chat for every action: pin, rename, servers, terminal, summarize, account and close. A chevron marks it. The More button is gone.
- Colors tell things apart: the permission modes, running tasks and the keys of the terminal.
- Subagents and the hidden screen sit in a bigger dock with a status ring. Drag it to either side and any height.
- No more sheets from the bottom: usage, model, folder, tasks and sign-in are dialogs right at the button that opens them, and long ones (folder browser, Select Text, GitHub repos) have a page.
- Cancel, Stop, Skip, No and Close Chat are red everywhere.
- Permissions are only at the shield, also in a new chat.
- Each agent remembers the last model and effort you used with it. There is no default to set any more.
- Chat tabs (off by default) are under the title bar, with titles.
- Running tasks show an icon and color for their kind: shell, monitor or timer.
- Terminal keys: one even grid, colored by what they do. A double tap locks Ctrl, Alt or Shift. The key editor shows the tray and lets you move a key.
- With Collapse Thinking off and plain replies, thinking is plain dim text.
- Servers has a new list, page and add form (Website From a Folder, or Command or Script), and a small "i" explains each setting. A server page shows the end of its log.
- Ask Agent rows say what the agent will do, then open a new chat with the request for you to send.
- One word for the system: Ubuntu. Settings has Update mtty and Update Ubuntu, and Agents has Update All Agents.
- One look everywhere: steps, chats, cards, code, dialogs, menus and bars all have the line, the corners and the color of the message box.
- OLED has a switch, Outlines (Settings, Look): on, everything is a thin line on clear black. Off, boxes are dark grey, as the message box was.
- OpenCode chats show their context right after you open them again, and how much of it came from the cache.
- The usage dialog has no title, and Customize is a row under Usage Stats.
- Usage Stats keeps counting chats that their agent has deleted (Claude Code does so after 30 days), and shows up to a year.
- mtty deletes no records of chats or subagents by itself any more. Your agents decide how long they keep their chats.
- Menus line up with their button and the page, and grow out of the button.
- The lists of subagents, local servers, branches and repos open in a wide dialog.
- A small "i" beside the settings that need it explains them in a few words, and the update dialog shows much more of what is new.
- The side menu is one calm list: each chat has its own outline, only one that needs you has a color, and older chats stand under History. Terminals are small pills, and Search and New Chat are at the bottom, near your thumb. Hold a chat to close it.
- Settings is one list with a page for each thing, and far less text. The app update has its own page, and Donate is at the top.
- Steps use the whole width of the chat and say more without opening: the changed lines of an edit, the end of an output, the error, the hits. A running step has an hourglass that turns over.
- Buttons are flat and solid, each with a color for what it does. The thinking wave is new.
- The motion of the chat is faster, with a Chat speed slider in Look. Motion has three levels: Full, Less and Off.
- Wide tables keep their full width: drag them to the side.
- A failed step shows its log: tap the button that failed.
- What mtty tells each agent is almost five times shorter. The rest is in guides that agents open when they need them. Voice mode explains itself once per chat.
- KDE Plasma waits for you to press Open. "Start when opened" on its page brings the old way back.
- The terminal uses the monospace font of the phone. The other fonts and the blur are gone.
- Backup shows its folder (tap to change it, Download/mtty by default) and the name of the file.
- Auto Clean is off by default. Turn it on in Cleanup.
- New installs use Ubuntu. A phone with Debian, Fedora or Arch keeps it, and can move to Ubuntu.
- mtty looks for updates each time you open it, at most every 30 minutes.

Fixed
- Linux: 1 GB or more of dead files from deleted hard links goes away by itself, some days after the update.
- Linux: programs written in Zig and Rust no longer crash or lose output now and then (a register that the engine changed).
- Restore: hard links stay links, and a restore that does not fit stops before it changes anything.
- Restore: the programs come back also when the new system has other users and groups.
- Chats stay where you read when you come back, and the app and the bubble show the same place.
- Voice: in languages other than English a line ends 1 to 1.5 seconds sooner, and nothing runs while nobody talks. Dictation with automatic language no longer hangs.
- Helpers: Oh My Pi works as a helper again and has all your tools. A helper that still works in the background is not cut off.
- The usage costs are right after a new price list, and an account that waits for a chat no longer shows Loading for ever.
- A job that a subagent runs in the background shows in the running tasks, and the subagent says that it waits. It looked done before.
- A delegate shows in the list while it runs, also when its agent waits for it.
- A delegate that ends its turn while a command still runs in the background goes on when the command ends. Before, mtty stopped it and said that it was done.
- A delegate that cannot start says why. It said "Started" before.
- Idle chats and terminals use far less CPU: mtty waits for a file and no longer looks at it 10 times a second.
- Usage counts a chat once after a rewind or a switch of the account. Your old totals can go down.
- A schedule for once whose time is over no longer starts a chat when you switch it on.
- Files that you attached go from the temporary folder after a day, and pictures of old chats take 1 GB at most.
- Search in other alphabets is much faster, and a new search ends the old one.
- A new Linux system gets the real `adb`. An agent that needs Node.js takes the one of the system when it is new enough, which saves 200 MB.
- An update of OpenCode or Oh My Pi no longer hangs when its download stops.
- Linux desktop: no key stays pressed when the link ends, and a very long copied text no longer ends the link.
- A message that starts with `<` shows in the chat. Only the agent saw it before.
- A message that waits while you press Stop stays in the chat with a note, when the agent did not end in time.
- Long answers cost far less while they stream, and an idle chat that nobody looks at does nothing.
- The page of a subagent opens and updates much faster in long chats. `/export` of a long chat takes no time.
- After a restart of mtty you get one "done" for a chat, not one for each old turn.
- A terminal with very wide or decorated output takes 64 MB of history at most. It could take 500 MB before.
- Backup without sign-ins: a settings file with a key in it stays out, and What's Inside names it. It was in the backup before.
- Backup: the browser of mtty stays out (120 MB). Install it again after a restore.
- After a restart of mttyd, an answer to an old question can no longer reach a new one.
- An idle terminal draws far less for its cursor, and the search in a long terminal no longer blocks the screen.
- A subagent inside a subagent keeps its steps on the screen.
- A JSON file with very deep levels no longer crashes the app.
- Screenshots that you attach are smaller.
- Dictation with automatic language no longer freezes at Stop. `mtty.local` follows a change of the Wi-Fi.
- Linux desktop: Firefox and VLC cost far less in the background.
- The servers of a chat have smaller buttons, with Edit and Open in the browser, also while a server starts.
- Pictures have arrows at both sides. A picture opened from a file goes on to the others of its folder.
- Usage says why an account shows old numbers, and its lines fit on the screen.
- Rewind to the oldest checkpoint works when the store is full.
- A form jumps to the question that still needs an answer. Voice settings ask before they delete the models.
- mtty Remote no longer gets slower the longer a reply streams. A message sent while the agent writes keeps its place, and a file goes to the chat where you picked it.
- An open dialog no longer stays over another chat, and a cut-off swipe no longer leaves the side menu half open.
- The password of the key proxy is hidden in the output of a command, and the page with the backup password takes no screenshots.
- A copy of the backup to your PC keeps the old one until the new one is in place.
- Runs of other agents that an agent started no longer fill the list of chats.
- A run that hits its agent's usage limit shows as failed, not as done.
- Two messages sent close together left the second one hanging under the chat. The usage in an open chat or bubble stays up to date, also between replies.
- Commands that agents ran with a time limit could hang for ever: Ubuntu 26.04 has a bug in its new "timeout". mtty uses the older one.
- Another app on the phone could catch the token of the agents. It now opens only their tools.
- Subagents that still work were missing for a while when you opened a long chat.
- The output files of chats grew without end. They shrink after each turn, and go when a chat closes.
- Antigravity and other agents showed Sign In although you were signed in. A network error no longer counts as signed out.
- Usage loads the new numbers after a reset, and Usage Stats opens at once after a restart.
- mtty checked each local address in a chat every 4 seconds, also its own. It checks less often now and leaves those out.
- The bottom bar covered the end of Settings, and the screen flashed when the keyboard closed.
- Settings that did nothing: the shell of a terminal opened from a chat, hidden models with a second Claude account, the desktop in the menu.
- A change of the MCP servers reaches every Claude account.
- A crash in the delete dialog of Cleanup and in the dialog of a key found in Ubuntu.
- A crash when an agent asked a question while the app was not in front.
- mtty Remote shows the Claude Code models again.

## 3.9.0

New
- Voice mode understands you much better: a new speech model (NVIDIA Parakeet) makes about half the mistakes, also outdoors and with an accent, and knows names such as Claude, OpenCode and Codex. The next voice chat asks to download it (139 MB). Your voice still stays on the phone.
- Voice mode shows both voices in one picture: you below the line, Doosha above it. You see who talks, and when you talk over her.
- Voice mode and the microphone button say when they are getting ready. A short buzz tells you that they hear you now.
- The noise filter is off by itself with headphones, where it only costs words. Your own choice stays.
- A new backup: one file in Download/mtty that any PC opens, by hand or every night. It holds your projects, chats and settings, without caches and programs, so it is small and takes seconds to minutes. mtty reads the whole file back before the old one goes. With a password it is a zip that 7-Zip opens. Sign-ins stay out until you turn them on.
- Backup: What's Inside shows the big folders and lets you leave some out. A copy can go to your PC or to Google Drive by itself.
- Restore finds the backup in its folder, and installs your programs and agents again. Files of the older backups still restore.
- An hourglass shows when a step only waits.
- The screen that an agent tests an app on is a button at the edge of the chat, under your subagents.

Changed
- New messages, steps and the text of a reply rise in, as in the message box.
- Steps have no icon at the start any more. A subagent looks as any other step, at its start and at its end, with its agent, model and effort.
- The page of a subagent looks as the chat: black bar, Back, pictures, Select Text.
- Settings, Look: a real chat stays in view and changes with each setting, and the settings have a better order. Quick reactions, Linux sound and project icons are in Chats and alerts.
- One word for each thing in the whole app, and less text: subagent, step, folder, server, password.

Fixed
- Battery: mtty could keep the phone awake all night when its engine had stopped.
- OpenCode: its own subagents show as subagents, with their page and their end, and their thoughts no longer mix into the chat.
- Two crashes: many subagents at once, and a broken picture of size 0.
- Programs in Linux could see the files of a wrong folder when they reused a file handle.
- Another app could reach the picture of the Linux desktop.
- A linked SKILL.md could point mtty at a file outside its skill.
- "Continue with Another Agent" and Read Aloud no longer hang when something fails.
- An opened run of steps stays open when you scroll. The permission shield follows the setting at once.
- Pasting many lines into the terminal scrolls to the end and lets go of Ctrl and Alt.
- mtty on your PC: images stay with their own message, and pairing again opens no second connection.
- agentADB works on Android 11 and 12.

## 3.8.0

New
- The bars of voice mode are as wide as the card and twice as high, and move in time with the voice.
- Start a new chat with voice mode: the button is in the message box of a new chat too.
- The voice has its own volume, in voice mode and in Settings, Voice. 50 is the normal loudness, 100 is twice as loud. It no longer changes the volume of your phone.
- Settings, Voice: pick the microphone, and turn the noise filter off. Voice mode learns how loud you are at each one.
- Usage Stats: what your tokens would cost at API prices, each day by agent, what the cache saved, your busiest hours, and the models, agents and folders behind it. The usage sheet itself shows only your limits.
- The side menu shows the name of each tool, your usage as a live ring and the colours of the agents. The search is a button that unfolds, open chats are slim, and old chats sit in a box of their own.
- Pictures that an agent reads show under the step, as in any chat.
- The summary of changed files under a reply counts every change of the turn, also those that a script or a formatter made. (Projects in git.)

Changed
- The cursor of the message box and of the terminal glides and fades. In the message box, new letters rise in and the box grows smoothly.
- Talking over Doosha works with a normal voice, with headphones and on the loudspeaker, and the first word is no longer lost.
- Sheets open and close faster, follow your finger the whole way, and stand still at the bottom while they grow or shrink.
- Menus are black on OLED, as the sheets and dialogs.
- Holding a chat shows a short menu at the chat. The preview, Copy Path and Hide from the List are gone; chats that were hidden show again.
- Voice mode has its buttons small in one row, in the icon style of the app.
- Fewer labels: Usage, the chat menu and other sheets no longer repeat the title of the chat.
- One quiet notification: "mtty is running". The one that counted servers is gone.

Fixed
- A bubble closed itself after a message or a stop, and could leave a second, dead bubble of the same chat. A bubble that you drag away stays away until the chat has news.
- The first answer of a Claude Code chat shows its context, once mtty has seen the model.
- A command that starts with a short sleep no longer shows a wrong end time.
- Work that your agent hands to another agent shows as a card again: a tap opens its chat, where you can talk to it or stop it. (Missing since 3.6.0.)
- The page of a helper shows its numbers again: context, steps and time.
- A Codex chat tells again that a newer Codex is out.

## 3.7.0

New
- Settings, Voice: a page of its own for voice mode, with volume, how patient it is, and the models.
- agentADB (`pp`) is part of mtty: your agents test Android apps on a hidden screen with nothing to install, and it updates with the app. It is written new in Go: a check takes 0.03 s instead of 0.5 s, each step tells the agent what changed on the screen, and many steps go in one call. It needs Always-on ADB (Settings).
- Peek at your agent while it tests an app: a pill in the chat says what it tests, and a tap shows its hidden screen live. It is only to watch, and nothing of it runs while it is closed.
- Agents use agentADB in place of plain adb: mtty sends them to the right pp command, and lets nothing change your phone or other apps without you. Your own terminal keeps plain adb. (Settings, agentADB, Plain adb.)
- Settings, agentADB: agents use only a hidden screen and only the apps of the project, until you allow more. pp tells an agent which hidden screens belong to other agents.
- Settings, Voice can keep a voice log on the phone, to tune when mtty sends. Off by default, no sound in it.
- Voice mode says a short "Let me check" when the agent starts to work without a word.

Changed
- Voice mode sends fast after a whole sentence, waits when you stop in the middle of one, and never sends while the microphone hears you. Your pauses stay in one message.
- With headphones, talking stops the voice easily. On the loudspeaker, only clear speech does.
- The voice plays on the media volume of the phone, not on the call volume.
- The download is 23 MB, not 105 MB: a voice model that nothing used was in it.
- The effort of a chat changes only when you tap Apply.
- The title bar shows the project, with no agent icon. The terminal icon of a command step no longer moves, and tests have no lab glass.
- Under a reply: Copy, the speaker, then More.
- What runs for long shows at the top left of the chat, with a ring that fills up to its end.

Fixed
- Every open chat floats as a bubble while mtty is not on screen, also one that starts later. In the app, no bubble shows.
- A command that runs for minutes no longer disappears from the chat when you send a message.
- Helpers that still work in the background no longer show as failed, and "done" comes only after the last one.
- The / commands show again in bubbles and in chats with no terminal.
- Rewind waits while a helper still changes files.
- Search in the chats is more than twice as fast.

## 3.6.0

New
- The engine behind the chats is now written in Go instead of Rust. Your chats, settings and logins stay as they are.
- mtty on your PC: a Usage page with the limits of every account and the tokens of every agent, model and folder; a Servers page to start, stop, open and read the logs; and a Look page with theme, accent, chat text, font, width and more.
- Chats and terminals open again by themselves after Android stopped the Linux system.
- A cleaner terminal: two rows of keys, bigger text, A- and A+ in the top bar.
- `mtty-delegate send` gives a message to a helper that works.
- The output of `/context` and other commands of Claude Code shows in the chat.

Changed
- "Put to Sleep" is now "Close Chat": the agent ends, the chat stays in the list.
- All Agents and Accounts sits right under the limits on the Usage page.
- OLED theme: sheets and dialogs are black. A new mark on the About page.

Fixed
- Bubbles no longer disappear when you lock the phone.
- mtty on your PC: long chats open at once and replies stream smoothly. Attached files can be sent.
- A rare crash of Go programs in the Linux system.
- Cursor starts again in a new folder.
- A closed pi or Oh My Pi chat is no longer deleted after a week, and a message that waited in Claude Code when the app was updated is no longer lost.
- The app icon fits a round frame.

## 3.5.4

Fixed
- Crash immediately on launch in the v3.5.3 release APK caused by `moonshine-voice` pulling in unused `work-runtime` whose startup initializer broke under R8.
- Keep `ai.moonshine.voice` JNI classes in release R8 builds so on-device speech recognition works reliably.

## 3.5.3

New
- Upgraded on-device speech recognition from offline Moonshine v1/Base to true 80 ms incremental **Moonshine v2 Streaming (`small-streaming-en`)** via `moonshine-voice 0.1.6` — faster live words (150 ms updates), tighter end-of-turn latency (450 ms), constant CPU on long turns, and ~18 MB smaller APK (dropped `sherpa-onnx`).

## 3.5.2

New
- Speaker button under every agent reply to read it aloud on-device with Doosha (tap again to stop).
- Chat terminals stay as reusable tabs with a glass tab strip (`← Chat`, terminal tabs, and `+` for extra tabs).
- Phone-friendly terminal utility strip above the key tray: Paste, quick `/ ~ - _ &&` symbols, jump-to-bottom, and 1-tap keyboard hide.

Fixed
- Edit diff viewer shows only changed hunks with 3 lines of context instead of dumping the whole file from line 1.
- Expanded tool calls keep a full-width title bar cleanly on top of their details.
- Restored clearly visible animated icons and accent pulse on running tool calls.
- Composer shield button now opens permission modes directly instead of duplicating them inside the model/agent sheet.
- Local server detection ignores system/infra ports (ADB 5555/5037, SSH 2222/8022, and ports below 1024).
- Non-hidden thinking now stays expanded in compact tool runs and subagent chats too.
- Cleaner chat title bar with a dedicated agent badge on the left and clearer Appearance preview caption.
- Removed duplicate Agent and Account item from the 3-dot chat menu; Voice Mode button stays visible while agents work.
- Enabled left-edge swipe to open the side menu from Terminal.
- Local Servers rows now show direct Open and single Start/Stop icon buttons instead of a Copy Address menu.
- Slash command hints now appear as a clean vertical glass list instead of cramped horizontal pills.
- Compact Agent/Model sheet: model list starts collapsed, effort is a single swipeable `< level >` stepper row, and the permission shield sits on the right side of the agent/model pill.
- Accent colors now apply across the whole app (switches, Material primary controls, active bottom-bar tabs, and sidebar).
- Bottom bar stays visible as a tab switcher across tabs and mirrors cleanly in the menu sidebar.
- Separate Settings toggles for the Microphone dictation button and the Voice Mode button.
- Waiting on background monitors/timers now shows "Waiting" with an hourglass instead of "Thinking" with the wave spinner, and transient mttyd reconnect hiccups wait longer before forcing a daemon restart.

## 3.5.1

New
- Voice mode uses the latest compatible Doosha voice automatically (no pinned version), with an update prompt in Settings and in voice mode when a newer voice lands.
- Voice mode waveform reacts much more vividly to both your voice and Doosha's replies.

## 3.5.0

New
- A new chat is the chat screen itself (phone and PC web page). You send, and the same screen goes on.
- The side menu moves with your finger over the chat, and the chat sinks back behind it. Tools have one place in it.
- Three dots in a chat open a small menu: Pin, Rename, Servers, Terminal, Summarize, Agent and Account, Put to Sleep.
- A helper has its own button in the chat, with its live state.
- Stop works for the subagents of Claude Code too.
- Usage: one chart and one list. The effort levels of a model are one entry.
- New greetings.
- Voice mode: talk, see your words as you say them, and hear the answer. It all runs on the phone. Talk over the voice to stop it.
- The microphone button uses the same speech model once you have it.
- Your agents can play sound (Settings, Look, Linux sound). Other programs start muted, and their chat asks. Loud sound is always turned down.
- Type to a helper while it works (phone and PC web page).
- Change chats faster: hold the menu button and slide to a chat, or turn on a row of faces over the message box.
- Servers in groups: what needs a look, what runs, what is off.
- Antigravity shows its checklist as a card, and its web searches as such.

Fixed
- Java and other programs with a JIT did not start in about 6 of 100 tries.
- The answer of a background helper comes again when its chat could not take it. A helper is not stopped after 10 minutes any more.
- Claude Code cannot start another agent hidden from you.
- Antigravity showed "No answer from the service" while it only thought. It says "Thinking" now.
- The note that a helper ended is a quiet line, not a message of yours.

## 3.4.0

New
- Unified New Chat and Chat layout: starting a new chat uses the same top bar and floating glass composer as an active chat, with compact folder, branch, and permission pills right above the box.
- Redesigned left side menu: full-height OLED panel with a `+ New` button, search, compact horizontal shortcuts, tighter session list, and a clean icon footer.

Better
- Faster `fastroot` file I/O and process startup: 1-syscall `openat2` fast path, `NOFOLLOW`-first `stat`/`statx`, `tpidr_el0` hook-stack lookup on glibc, `-O3 -flto`, `CTR_EL0` cache-flush checks, and `<128 KB` library caching (up to 1.8× faster open/read, 1.4× faster stat).
- Much smoother terminal bursts and scrolling: VSync PTY coalescing, dirty-row `libghostty` reads, SIMD escape scanning, and scroll-rotated `RenderNode` caching.
- Much smoother long AI chat streaming: incremental sealed-block markdown, off-main syntax highlighting and diff computation, O(1) live-tail `ChatMerger`, and isolated chat list recomposition.
- Faster `mttyd` daemon and lower idle battery: `mimalloc` allocator, `-O3` release build, `inotify` replacing 200 ms polling loops, zero-copy PTY frames with batched WebSocket flushes, ring-buffered `ptyhost`, and zero-fork bash integration and `mtty-fast`.
- Faster cold start and subprocess launch: build-time `mttyd.tar` hash, streaming tar unpack, cached `/usr/lib` path lookup, lazy brand SVG parsing, and `FileObserver` service watching.
- Lower Desktop GPU/CPU overhead: stopped 500 ms 60 Hz redraw spins, split cursor into its own overlay, cached GL attribute locations, and fixed O(N²) input slicing.

## 3.3.0

New
- mtty on your PC (Settings, Servers and remote access): your chats and the terminal in the browser of your PC, in the look of the app, with nothing to install. It works over Tailscale or your Wi-Fi. Pair the PC with a code from the phone; the phone lists the paired PCs and removes them. Off by default.
- On that page: live answers, steps with their changes, approvals and questions, model and permission mode, New Chat, New Chat from Here, Rewind Files, search, files by drag and drop, three themes.

Better
- The permission mode has icons that say what they do: a shield that asks, passes what is safe, or is off. The hand is gone.
- A helper may ask another helper, but no deeper, and a chat runs at most 8 helpers at once. A loop cannot burn your plan.
- All Usage says that linked Claude Code accounts share their numbers.

Fixed
- Programs written in Go, such as TypeScript 7, crashed now and then.
- A step that runs is not named twice ("Running a command · ran a command").

Gone
- mtty sync, with its page in Settings.

## 3.2.0

New
- The menu is one list of all your chats: pinned, open, then the earlier ones by time, with the search and one "Show all". The separate Chats page is gone.
- New Chat stays in the folder of the chat you come from. The home screen shows the chats of the picked folder.
- Usage: a big ring with the forecast, small rings for the rest. Customize hides, moves and picks what shows, as rings or bars.
- New icons in one line style that fits the cat: menu, chats, terminal, usage, servers, helpers, settings and more. The buttons at the top have no grey boxes.
- Protect other folders (Settings, Chats and alerts): an agent can change only its own project, not your other projects or the phone storage.
- Setup in 4 pages: pick an agent by what you have, and it installs and signs in with one button.
- Your own provider: add any service or server with the OpenAI API by its address and key, with Get Models and Test. OpenCode, pi and Oh My Pi use it.
- Check mtty (Settings): one tap finds what is wrong and says what to do.
- One switch for the backup of every night, to your folder, the cloud or both.
- Agents are in two groups: fully supported (tested before each release) and extra.
- A chat that takes too long to start offers a way out, and your message stays.
- Restart the Agent in the More menu of a chat, when its commands no longer start.
- New Chat from Here, in the menu under a message: a new chat with the same agent and the messages up to that one. The old chat stays.
- Rewind Files to Here, in the menu under your message: the files of a project with git go back to how they were before it. You see what changes first, and Undo brings it back. Settings, Chats and alerts turns it off.
- Pause after many steps (Settings, Chats and alerts): a long turn stops after 50, 100 or 200 steps and waits for Go On.
- A question form has "Something else" for an answer of your own. Your own / commands show in the list.
- The Servers page shows how much memory the servers use.

Better
- The menu button stays in its corner and closes the menu from the same spot. A dot says when a chat needs you, is done or failed.
- A chat that wakes opens over what you see, with no jump to another page.
- Chats with a lot of text scroll and type with less work for the phone. Long model lists open faster.
- Light theme: green and grey text are darker and read well.
- A step that failed says so ("Tests failed").
- mtty checks its sessions less often and the terminal host sleeps when nothing runs, so an idle phone uses less battery.
- Opening a link or sharing a file from an agent works with mtty in the background: a notification waits for your tap.
- Forms for servers, MCP and schedules ask before they drop what you typed, and show why a save failed.
- The files of helper runs go 30 days after the run ended.

Fixed
- A tap on a notification opens the bubble of its chat, or the chat in the app when bubbles are off.
- The keyboard stays closed when you switch between bubbles.
- Ten or more pictures on screen no longer load again and again.
- After Quit, a widget on the home screen no longer starts the servers again.
- A full backup holds the newest rows of databases, and says so when it cannot.
- A copy between Linux systems goes on, with its progress and Cancel, when you leave the page.
- Two bubbles of one chat no longer add a file twice.
- A mouse wheel and TalkBack can scroll up in a chat that works. Pinch zoom in the terminal follows the fingers. In landscape no button is under the side bar.
- After a restart of the engine, long chats come back in one step, and an answered question does not ask again.
- Stop before the first reply ends the turn. A message that a stuck program did not take shows as failed.
- A project folder with an open chat cannot go to the trash.
- A small backup stops when it cannot check itself for keys, and a stopped cloud backup really ends.
- Links after emoji in the terminal open the right page.
- Codex 0.180 starts again. Its program grew so big that Linux on the phone could not run it.
- Oh My Pi finishes its answers: a chat no longer says "Working" for ever.
- A sleeping chat wakes with the permission mode it had.
- Hermes says why a turn failed, for example a model that costs more than your credit. A new Hermes chat starts with the model of the last one, and an answer no longer shows twice.
- `mtty-run <system> bash -c "…"` keeps the quotes of a command.
- Android 9 to 12: the app no longer stops at its start or when you open a chat, and the desktop and mtty sync do not get stuck.
- An agent whose program is gone no longer shows as installed (Hermes), so Install can repair it.
- Phones with an older Android kernel could not install agents: "tar: Cannot open: Function not implemented".

## 3.1.0

New
- Tables in a chat are easier to read: they fill the width, and a wide one scrolls sideways while its first column stays in place.
- Every message, yours too, has Copy and a menu: Select Text, Quote, Copy as Plain Text, Share. Checklists, struck text and long quotes show as such.
- An open step shows the command and its output in one block, with the time, how long it took and the whole output one tap away.
- A reaction of the agent sits on the line under your message, not on the bubble.
- Settings, About, Licenses shows the licences of all parts.

Better
- Sheets follow your finger, and sheets, menus and steps open and close faster.
- A step no longer moves while you scroll over it.
- A notification that an agent sent opens its chat, and goes once you saw the end of that chat.
- The file editor keeps unsaved text, and asks before it saves over a file that changed.
- The app asks before it removes a schedule, a synced folder or a device.

Fixed
- A message that you send while a chat starts is no longer lost, and Stop ends commands that ignore it.
- Schedules follow a new time zone, and one that fails tells you.
- Open chats come back after Android ends the terminal host, and a restart of the engine keeps the pictures you sent.
- A queued message that you tap to edit leaves the chat only if the agent does not have it yet, and it brings its files back.
- A reply typed in a notification stays there, with the reason, when it could not be sent.
- After a usage limit the message goes again with its files, and a change of the effort does not take its place.
- History search finds text with quotes and line breaks, very big chats, and OpenCode chats that it left out.
- A stopped helper that had finished keeps its result, and one that left a program running no longer hangs.
- A hardware keyboard types into a terminal at once.
- A download of an agent on a dead connection stops with an error, and the Node.js of mtty stays up to date.
- A chat that you start from a bubble opens in the app.
- The home screen scrolls in landscape and with large text, and dialogs keep their buttons there.
- The small backup keeps the chats of projects with "token" or "secret" in the name.

## 3.0.0

New
- Home shows the chats that need you first. Open chats are cards, past ones are quiet lines, and a chat can sleep and wake.
- A setup guide asks one question a page while Linux installs.
- Share text and files into mtty from any app.
- Settings has 8 rows and a search. Usage opens over the chat as a sheet.
- Servers: one line and a switch for each, with Open, Log and Stop, and help after a crash. Tailscale tunnels say what they are for.
- Chats use plain words: result rows, the changed files under a turn, calmer approvals, and a working row that tells the time. Step icons say what a step does.
- Helpers: a card for each hand-over, a pill while they work, and @ to pick one.
- Programs in Linux can play sound on the phone, and `mtty-api speak` reads a text aloud.

Removed
- Voice mode, Read Aloud and Doosha, the Storage tab, the guides page and the XFCE desktop.

Fixed
- Pictures in a chat keep their shape and stay loaded, so the list no longer jumps. The viewer shows them at full size.
- A message always goes to its own chat. A failed one stays there, and a draft survives a restart.
- Alerts work on Android 9 to 12. An alert with a cut command has no Allow button.
- Full backups are no longer pruned by small ones. The small backup holds new files and repos in group folders. A restore checks the whole file first.
- A settings file that does not parse is never overwritten.
- Schedules keep their time, and one that Android blocks asks for a tap.
- The app talks to its daemon over a private socket, not over a local port that any app can reach.
- Terminal: Delete no longer freezes it, and arrow keys and AltGr work in every program.
- Linux: hard links keep their count and name, small programs start twice as fast, and one stuck program stops no other session.

## 2.2.6

- Navigation & icons: floating glass pill bar with 4 real tabs (Chats, Projects, Servers, Settings) and consistent icons across screens, sheets, and rows.
- Usage limits & cache: usage-limit pill above the composer with `LimitDialog` (auto-resume, handoff mode, account switching), cache-aware resume prompt when prompt cache is cold, and Antigravity quota detection.
- Background subagents: permission prompts with inline Allow/Deny notifications, monitors pill in chat and subagent views, and `mtty-delegate --bg` notifications across CLI and MCP.
- Bridges & polish: T3 Code ACP and Claude bridge hardening, plus `"New chat"` title fallback for untitled chats.

## 2.2.5

- Thinking row in chats, subagents, and New Chat now uses the **Wave** mark (`WorkingMark`) instead of the generic 2D loading circle.
- Animated UI icons: rotating `Attach +`, crossfading `Send ↔ Stop` with subtle Stop pulse while running, pulsing `Subagents` badge/icon when working.
- Monitors & Tasks sheet now labels timed monitors cleanly with an accent tabular-digit timer pill.
- Fixed stale image cache: `Mttyd` now revalidates cached images by `mtime` so overwritten files refresh without serving old bitmaps.
- Defaults now match the standard setup: `OLED` theme, `Compact` chat text, `Normal` chat font, `Compact` tool steps, `Collapse Thinking` off, `Quick Reactions` on, `Agents Offer Project Icons` off, and `Wave` spinner.
- Docs: refreshed README and website screenshots (including a perfected live `chat.png`), and archived legacy design docs under `docs/archive/`.

## 2.2.4

- Thinking animation: new faster **Wave** mark is now the default, with `Sphere`, `Yarn`, `Laser`, `Knot`, `Cube`, and `Lattice` as optional choices in Settings, Appearance.
- Tool & status marks: animated swinging hammer for running tools, animated green checkmark and red shaking X for tool results, bobbing down arrow for update downloads, and a clean 2D circle spinner for generic loading.
- Settings, Appearance: added a live chat preview card reflecting theme, UI scale, effort style, chat text/font, tool steps, collapse thinking, and animated marks with replay.
- Drawer: single `≡` menu button now rides cleanly inside the drawer header as it slides, with a more responsive swipe gesture (`56 dp` / `500 dp/s`).
- Timer pill: compact durations (`20/30s`, `10s/3m`, `1m30s/5m`, `1h10m/2h`).
- Icons: centered cat-ear terminal mark in true `#FF9F0A` orange with a dark gunmetal card backing and rim so it stays crisp on OLED black.
- Internal: renamed `ui/glass` (`Glass*`) to `ui/kit` (`Ui*`), and made `pp display hidden` persist across shell calls.

## 2.2.3

- Updated the app icon, project icon, and website/README icon with the new gunmetal + orange cat-ear terminal mark on OLED black.

## 2.2.2

- Drawer: the screen's menu button now fades out as the drawer slides in, so two menu buttons never show at once.
- Chat: scrolled messages no longer bleed behind the floating top header bar.
- Local Servers: added a "Stop All" button when two or more registered services are running.

## 2.2.1

- Monitors, `sleep` / `time.sleep` / `timeout` waits, and any foreground tool running over 10 s now show in the monitor pill above the composer and on inline tool cards, with a live timer and expiry time when stated.
- Code blocks and Markdown tables now use a compact 32 dp copy button with a brief checkmark confirmation, and tables can be copied as Markdown.
- Antigravity replies no longer split mid-sentence when thinking chunks arrive between text chunks.

## 2.2.0

- Landscape: the app follows the auto-rotate of the phone.
- Antigravity: the context window shows from the first update of a turn, not only at its end, and new chats of a known model start at 0 %.
- Antigravity: Gemini 4 and Gemini Helium models get proper names and the Gemini icon.
- Antigravity: Usage shows the last known quota at once after a restart and refreshes in the background.
- Antigravity: a reply no longer stays hidden while a background command of the agent runs.
- A chat no longer loses its live reply after mttyd restarts or the chat reopens.
- Your own text in the global AGENTS.md of Codex, OpenCode and pi stays: mtty keeps its notes in a marked block.
- Switching the Claude account in a chat is faster.
- Tapping a word in a reply opens the right file or project, also with a trailing period.
- The Usage page no longer redraws every second.
- The image viewer has glass buttons.
- A chat bubble shows the icon of its project, or the agent face when the project has none.
- pi and Oh My Pi chats run on a bridge built into mttyd (no Node script).
- mttyd no longer cascades one crash into others through a locked mutex.
- The terminal core, fastroot, agentADB and the X server source now live in this repo.

## 2.1.0

- Quit mtty: the Quit action of the notification, a new last row in Settings and an optional drawer shortcut end all sessions, servers and the Linux system, then close the app.
- Collapse thinking (Settings, Appearance, off by default): the thinking of the agent shows as one row, like a tool call. A tap opens it.
- Claude Code chats get a real title again in the drawer and the chat bar, not "New chat".
- Project icons: mtty finds the icon a project already has (icon, logo, app launcher, favicon) and shows it in front of the project name in the drawer, Chats, the chat bar, New Chat, Schedules and Usage.
- The menu drawer has one menu button, in its header, in place of the close button.
- The outline of a bubble follows the rounded corners of the bubble window.
- Safer Linux system install: the download is checked before it is unpacked, and a failed unpack leaves nothing half written.
- Many fixes for stability: no lost or doubled messages when you send fast, no hang when the terminal host stalls, no freeze of a chat during large reads, and cleaner shutdown of servers and agent terminals.

## 2.0.1

- Bottom sheets now hide the keyboard when they open.
- The "Thinking" indicator stays at the bottom of the chat list instead of floating over earlier messages when you scroll.
- The menu button moves smoothly with the opening and closing drawer.
- Fixed New Chat getting stuck on "Starting…" on error or disconnect, and prevented a pending first message or a closed session from leaking into an unrelated chat after restarting mttyd.
- Storage: removed the redundant bottom "Open in Files" row and added total cleanable size to Clean All.
- Effort pill labels now show full names (e.g. Medium) in the same regular font as the model name.

## 2.0.0

- New daemon: mttyd is now one small Rust program in place of Node. It uses about 12 MB of memory in place of about 60 MB, starts at once, and keeps the same sessions, chats and settings.
- The `mtty-*` commands (`mtty-api`, `mtty-svc`, `mtty-screen`, `mtty-run`, `mtty-delegate`, `mtty-help`, `mtty-browser`, `systemctl`) are part of the same program and start faster.
- Chat only for Antigravity, Hermes, Cursor, Grok, DeepSeek, Codex and OpenCode runs through one ACP bridge, also in Rust. Edit cards keep their diff.
- A terminal window is a plain terminal: mtty reads no screen to make a chat.
- Removed: the Syncthing option, Local AI (models on the phone), the in-app file explorer (use the system Files app), offline dictation (dictation uses the Android speech service), the Metrics and Processes screens, and the Changes screen.
- Settings for the MCP servers and the CLI options of each agent.
- A new file viewer, a pill for localhost servers, Antigravity steering during a turn, the scheduled job pill, live delegates side by side, and Clean All in Storage.
- Unified agent, model, effort and permission picker in one sheet with agent logos only.
- Streaming file attachments up to 512 MB with no memory spike.
- No "No link" popup at start.
- Major performance pass (faster frames, lower daemon CPU and flash writes) and bug fixes (no ghosting tool cards, cleaner Usage reorder button).

## 1.5.2

- The Subagents list of a chat shows only the subagents of that chat, not those of older chats in the same session.

## 1.5.1

- Fix the start of Antigravity (agy) 1.5.22 and newer: it stopped with "mkdir /root: read-only file system". fastroot now handles every system call of a very large program.
- Antigravity chat: a scheduled job shows the right task number.
- Glass UI redesign with a compact scale.
- New Logs screen.
- CloudBackup and Tunnel.
- The documents provider (Android file picker) works better.
- ACP agents: fixes of the message queue, background tasks and delegate.
- Fix ghosting on the screen.
- Includes 1.4.1 (below), which had no GitHub release.

## 1.4.1

- Fix the model sheet of a chat: it asks for the current model list each time it opens, so the model name, the effort row and the model choices work again in the full screen app. The pill shows the model name, not its id.
- Settings, Models asks for the lists when it opens.

## 1.4.0

- Antigravity gets full chat support: clean model names with per-model effort levels (including Extra on Neon and Hydrogen, and hidden effort on Orchestrator), mid-turn steering for queued messages, permission mode on New Chat (without the broken Auto sandbox), Orchestrator Planner and Executor pickers in Settings, and a Skills page.
- Antigravity plan quotas show in Usage and All Usage, and refresh at turn end, once a minute while a turn runs, and on demand (no idle polling).
- Subagents show a robot button in the chat bar that stays after they finish, with a count badge only while subagents work. The subagents menu shows a spinner while working, a green check when done, or a red mark on failure, along with the agent CLI, model and effort.
- Cross-harness delegation: any agent can delegate tasks to another signed-in agent CLI (`mtty-delegate` or the `delegate` MCP tool), stream its steps in the subagent view, and stop a running delegate.
- Assistant replies are back in glass bubbles in chats and subagent views.
- Markdown `file://` and local path links render as highlighted short file names and open the file at the linked line in Files on tap.
- Queued messages stay at the bottom of the chat during running turns and chat reloads, and finished Antigravity subagents clear their active state.

## 1.3.0

- One look everywhere: every screen uses the same rows, pills and buttons, and every change of state moves. Lists of files, changes and processes have flat rows, as Chats.
- New Chat turns into your chat in place, and your first message shows at once.
- Earlier chats are under History, 2 for each project.
- The model pill says "Sonnet 5.5", not the model id. Its sheet holds the model, the effort and the permission mode; the title sheet holds the chat itself.
- The menu button moves with each bar.
- Settings, Voice is on the Settings home: voice mode first, the voice buttons are on, and a Doosha voice in the Linux system shows as a choice.
- The system Files app shows the Linux system, its home folder and the app logs.
- Less battery: 120 Hz only while you touch the screen, a performance hint for smooth frames, chat pictures leave memory in the background, no checks each second on settings pages.
- Faster commands: mtty puts the official Node in the Linux system, which starts about 3 times faster.
- Allow in Permissions opens the settings page when Android shows no question.
- A long think of Claude Code no longer says "No answer from the service".

## 1.2.0

- Voice mode listens all the time: download "Voice mode" in Settings, Voice (120 MB, on the phone). It hears when you finish (a pause, or the end of a sentence), and you can talk over the reply to stop it. The phone's echo canceller keeps the reply out of the microphone.
- The menu floats over a blurred picture of the app, as real glass. The blur costs no GPU work while the menu is open.
- Project icons show on the Chats page from the start.

## 1.1.0

- A new look after the Claude app, in Glass and orange. Replies sit on the page with no bubble; chat lists and the menu use flat rows.
- A new working mark: orange embers that tumble in 3D with light trails, everywhere the app waits. "Thinking" has a moving shine.
- The menu: Active, Recents and More, with Settings and New Chat at the bottom. It closes with a full slide, at the speed of your swipe. The menu button stays in place when you change screens.
- The message box is one line until you tap it; then it shows the model, effort and permission mode (Bypass in red).
- New Chat starts on a home screen: a greeting, Quick Start, and a message box with your folder, agent and model. Type a first message, or start empty. All Options has the full form.
- Voice mode: the wave button of an empty message box. Talk, the message goes to the agent, the reply is read aloud, then it listens again. Works with every agent.
- Read Aloud can use a Doosha voice (the Doosha runtime folder), with no Python.
- Projects show their own icon (an app icon, a logo or a favicon they have). Settings, Appearance: agents can offer to make one for a project that has none.
- A new app icon: the cat head as a terminal window.
- Less memory for agent chats: the browser tools run in one process, not two (47 MB less each). Claude Code chats send no telemetry.
- The glass blur turns off while the phone is hot.

## 1.0.13

- Glass blur is smooth again: no square blocks or grain in the bars, the menu and the sheets.
- A chat shows one spinner. A running tool call has its own spinner; otherwise the chat shows "Thinking" below the last row.

## 1.0.12

- Faster start after an update: from this version on, the in-app updater installs the compiled start-up code with the update (the slowest frame of a cold start was 650 to 1200 ms, now about 180 ms). An APK from the Download folder still compiles later, while the phone is idle.
- A tool call that reads a picture opens by itself and shows it; closed, it keeps a thumbnail. A run of steps shows thumbnails of the pictures it read.
- mttyd no longer starts a program for each agent to see which agents are installed: chats answer without the short stalls this caused.
- Low memory no longer stops a build that is working; only a resting build daemon stops.
- Fixed: a swipe just after a tap in the menu could open a chat: a menu or dialog that closes takes no more touches.

## 1.0.11

- Chats: pin a chat to keep it on top. Swipe a chat to the right to pin it, to the left to close it. Open chats show the start of the last reply.
- Earlier chats are one list by day, with folder chips. Hold one for Preview, Resume, Pin, Continue in Another Agent, Copy Path or Remove.
- Search "codex: text" finds only the chats of one agent. New Chat has Quick Start chips for your 3 newest starts.
- The menu lists every open session first, the ones that wait for you on top, then your 5 newest earlier chats. Swipe right anywhere to open it.
- Sessions in the menu, chats and background tasks are separate rounded cards. The menu rows are more compact. All corners are rounder.
- Send, Stop, your messages, the first answer and desktop keys are see-through tints, not solid colour.
- Buttons, pills and cards sink a little while you press them.
- A tool call that reads a picture shows the picture when you open it (all agents; Codex view_image too).
- "Switch to Terminal" and "Switch to Chat" move between a chat and its terminal. Terminal keys have a glass edge.
- Chats search finds a chat with no title by the name its row shows.
- The spinner is a smooth arc. Tool calls show an icon, a spinner, check or error mark, and boxes for their input and result.
- Background tasks show how long they run, or the next run of a scheduled job.
- Tools has a Processes page: every process with its RAM, CPU and disk writes. Tap one to stop it.
- Tools has a Metrics page: what mtty costs the phone over 1 h, 24 h and 7 days (CPU, writes, memory, frames, battery).
- Tools has a Usage page: the limits of all Claude Code accounts and Codex, with no chat open.
- Storage has three parts: Projects, Files and Space. Space can clean /tmp by itself. Each part scrolls.
- The chat bar shows the chat title on top and the folder under it.
- Rows and menu items show a highlight when you touch them. The buttons under a row are smaller.
- Faster glass blur: smoother animations at 120 Hz.
- top, uptime and load averages show real values.
- mtty writes much less to the flash memory while OpenCode, Hermes or Antigravity chats are open.
- Claude Code rows show the Claude Code mascot.
- mtty sync 0.3.2: scans only the changed files.
- Fixed: a git commit in a project failed on .git/index.lock while mtty read the git status.
- Fixed: an agent with an update showed its version twice in Tools.

## 1.0.10

- Update channels are Stable and Beta. Beta gets builds of the newest work, made by hand; the nightly builds are gone. A phone on Nightly moves to Beta.
- Project groups on the Chats page and in the menu start closed. The header shows the counts and a dot for a new reply.
- A folder in ~/projects that holds git repos is one project. New Chat opens its main repo; "More in <folder>" holds the others.
- The menu has a Servers button at the bottom.
- The menu button shows how many chats have a new reply; their rows say "New reply".
- A bubble opens Changes and Files over its chat, not in the app.
- All popup menus use the glass style.
- The chat shows what runs in the background: shells, monitors and scheduled jobs, in one button over the message box. A tap lists them.
- A background task that ends or a monitor event is its own row, with an icon for done, failed, stopped or event, and the event text.
- Fixed: a copy of a reply stayed faded over the chat after you opened it again or switched chats.
- Fixed: after a restart of the chat service, a Claude Code chat showed the old model, and messages you sent during a turn were gone until Claude took them.
- Fixed: a command output that quoted a subagent result showed as a running subagent.
- The menu groups your sessions and recent chats by project. Tap an earlier chat to open it again. New Chat, New Shell and the pages are at the bottom, in reach of your thumb.
- The subagents button is the last button at the right of the chat bar.
- One way to each action: New Chat and New Shell are only in the menu; Tools has only the modules; the New Chat page has no Shell row.
- OpenCode titles have no "OC |" before them. The usage button shows the RAM when an agent reports no limits.
- Storage parts are Projects, Linux, Space and Cleanup.
- A terminal opens with a slide from the right side; the menu slides out when it closes; Storage parts cross-fade.
- More screens use the glass style: setup, sheets, guides, keys row, sync, agents, file viewer, alerts and progress bars.

## 1.0.9

- One way to move around: the menu button (top left of each page, or the sessions button in a chat) opens the menu with your sessions and the pages Chats, Storage, Tools and Settings. The tab bar at the bottom is gone.
- Chats holds your open chats and all earlier chats, by folder, with the search. History is part of it now.
- Each page has a back arrow at the top left.
- A chat shows Open the Terminal as its own button when it is the only action. The chat options no longer repeat the list of open chats.
- Tools has one row to the agents (Settings, Agents). Storage has one control for Projects, System, Overview and Cleanup.
- The usage button shows the RAM when the agent reports no limits.
- mtty sync 0.3: a progress bar and the percent done while a folder syncs; Activity shows errors in red; every found agent has a switch.
- mtty sync: "Control from Paired PCs" lets your PC use the chats and files of mtty from the mtty sync window. Off by default.

## 1.0.8

- Fixed: after a switch to another chat, the rows went away, came back one by one and the list jumped. The chat now shows at once.
- The sessions panel can start a new chat or a new shell, close a session (tap the X, then tap Close) and open All Chats, History, Storage, Tools and Settings.
- The sessions panel is a floating glass panel.
- In a bubble, the cat button is on the right, before the usage ring.
- The pictures that you send show under your message, not in its bubble. One picture fits in a fixed box. More pictures show as one row of thumbnails, and the last one shows "+3" for the rest. A tap opens the viewer.
- Fixed: a quick reaction of the agent to a finished background task showed alone. It now sits on the line of that task.

## 1.0.7

- The top bar of a chat is one row: the sessions button, the title, the usage ring and a More button. The row of session tabs is gone.
- The sessions button opens a side panel with all open sessions. A tap shows a session. A swipe on the title still goes to the next or the previous session.
- More holds Changes (with the count of changed files) and Open the Terminal. In the terminal, More holds Show Chat, Continue in Chat and Open in the Terminal.
- In a bubble, the cat button (open the app) is at the start of the bar.
- The arrow of the title sits at the end of the title. A long title ends in "…".

## 1.0.6

- Fixed: a reply with a quick reaction and text showed "[react: 👍]" as text. The reaction now goes on your message.
- Images of an agent reply show in their own row, not in the text bubble.
- The quick reaction hangs from the lower edge of your bubble, near its right corner. It does not cover the text.
- The agent picks any emoji for a quick reaction, not one from a fixed list.
- A quick reaction after tool steps also goes on your message.
- The shells pill sits next to the model line, in the same glass.
- Running subagents: a glass button with the subagent icon under the usage ring, with a count when more than one runs. A tap opens a screen with each subagent.
- The model sheet opens with every row closed.
- The model pill shows only the effort level: "Opus 5.5 · medium".
- The usage button has no outline ring: a soft disc holds the pie.
- Two windows on one chat (the app and a bubble) read the chat once, not twice.
- Less battery use when no agent works: mttyd looks at the sessions each 15 s, not each 1.5 s. Done alerts still come at once.
- Fixed: a touch on the screen right after a tap on a tab could stop on a tab between, for example Tools in place of Settings.

## 1.0.4

- Your open chats come back after Android ends the whole app. Each chat starts again on its saved conversation, in its folder.
- The app starts faster: after a full stop, the chats are back in about 3 s, not 6 s.
- Fixed: a first message with screenshots did not start the chat. A large message now waits until the agent reads it.
- Fixed: after a switch between chat tabs, a message of the tab before could show in the new tab.
- Fixed: two messages with the same words could replace the wrong bubble.
- Fixed: two quick messages could mix, and a retry could send a message two times.
- A queued message is no longer lost when the app stops during its send. The files of a queued message stay after a restart.
- Settings files of mtty are written so that a stop of the app can never leave a broken file.
- The app finds a mttyd that stopped and starts it again at once, not after 10 s. A mttyd that does not answer for 30 s starts again.
- When Linux cannot start after an Android update, the app tells you the cause.
- Less battery: the app keeps the phone awake only while an agent works, a service runs or the link is down. It also checks less often when it is not on the screen.
- The phone tools (clipboard, notify, ask, location and more) reach Claude Code, OpenCode and other agents through mttyd. Each chat no longer starts its own helper program.

## 1.0.3

- The chat options sheet no longer has the model and effort rows. Tap the model text over the message box to change them.
- The model sheet opens before the first reply of a chat. It showed "Loading" until then.
- Shells in the Background: a clear card for each shell, with its name, folder and command. Tap a card for the whole command and the output file.
- Your message shows its text first and its pictures and files under it.
- The image viewer buttons use the accent colour, so they show on each image.
- The model and effort line over the message box is a glass pill, so it shows over any message. Shell and subagent chips get their own row under it.
- Sheets are as tall as their content.
- The Changes button shows in each git repo. The count shows when files changed.
- Fixed: in a bubble, the model sheet of a chat on a second Claude Code account had no effort row.
- Fixed: in a bubble, the Changes button came only after the first reply.
- Fixed: after a switch between chat tabs, a copy of your last message stayed on the screen over the chat.
- Fixed: a chat with many pictures showed only its last few messages (in a bubble, or after a restart). It now loads up to 400 messages.
- Attached pictures get smaller before they go to the agent (long edge 1568 px). The upload is faster and the chat file stays small. This works for every agent.

## 1.0.2

- Changes: see the git changes of a project, with a diff of each file. Stage, unstage or revert a file or one change.
- The file viewer finds text, goes to a line, wraps lines, shows JSON pretty, shows images and can edit a small file.
- Files: breadcrumbs, sort, hidden files, a filter, recent files and git marks.
- Edit cards in a chat show their change as a diff.
- Update channels: Stable and Nightly.
- Fixed: a scheduled chat-only chat never got its prompt.
- Code colours for about 17 languages in files, diffs and chat code blocks.
- Markdown files show full GitHub Markdown: tables, task lists, alerts.
- Diffs mark changed words only where two lines are one edit.
- Agents can use the phone as MCP tools (clipboard, notify, ask you, location and more). A question names the agent and the chat that asks.
- Scheduled chats run also when mtty is closed (allow "Alarms and reminders" in Settings, Scheduled Chats).
- Usage: weeks, busiest hours, cache share, and totals by agent, model and folder. Hermes and Antigravity count too. A limit tells when it runs out at the current pace.
- Voice: offline dictation with no internet, and Read Aloud of replies with a voice you pick (Settings, Appearance, Offline Speech).

## 1.0.1

- Fixed: the chat crashed when a late message line met a queued message.
- Messages that wait in the queue now survive a crash or restart of the app.
- Hermes sign-in: key prompts, choices and long model lists now work on the sign-in page. The page names the model and provider that Hermes uses.
- A cancelled sign-in no longer says "Signed In".
- Chat errors of Hermes, Antigravity, Cursor, Grok and DeepSeek now show their cause, not only "Internal error".
- No more false "No answer from the service" while a tool runs.
- A message that the agent never took says so.
- The subagent screen has its back button on the leading side.

## 1.0.0

- The first public release.
