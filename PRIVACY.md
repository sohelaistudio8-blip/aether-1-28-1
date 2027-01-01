# AETHER Privacy Policy / গোপনীয়তা নীতি

Last updated: January 1, 2027 · সর্বশেষ হালনাগাদ: ১ জানুয়ারি ২০২৭

AETHER is a personal assistant app made for Yasin (package `com.yasin.assistant`).
It is not a company service. There are no ads, no analytics, no tracking and no
AETHER account.

AETHER ইয়াসিনের জন্য বানানো একটি ব্যক্তিগত সহকারী অ্যাপ (`com.yasin.assistant`)।
এটি কোনো কোম্পানির সার্ভিস নয়। এতে বিজ্ঞাপন, অ্যানালিটিক্স, ট্র্যাকিং বা AETHER
অ্যাকাউন্ট নেই।

---

## English

### 1. What stays on your phone

These are saved only in the app's private storage on the phone (encrypted with a
key kept by Android Keystore):

- Your settings: chosen provider, model, base URL, language, persona, voice
  choice, wake and call options, payment details text, and your API keys
  (OpenRouter, OpenAI, Anthropic, custom provider, ElevenLabs, Gemini, Telegram
  bot token and chat id).
- Chat history, agent list, agent memory (lessons), suggested instructions,
  client list, call notes and the daily log.
- A voice print (one average pitch number, not a recording) if you enroll your
  voice for wake-by-name.
- Backups are plain JSON files in `Downloads/AETHER/` and are written only when
  you tap backup. With "include keys" off (the default), the backup has no API
  keys. You control those files; delete them when you do not need them.

### 2. What goes to the AI provider you chose

AETHER can connect directly to the provider you selected in Settings. If you configure
and use the optional AETHER Cloudflare Worker backend, some Live Call traffic is
relayed through that Worker before it reaches Google:

- Your messages and the recent chat history needed for context.
- Text from the screen or other apps only when you ask for an action that
  reads it (for example read screen, a social action, or a browser helper).
- Photos you take with `look_camera`, video frames (and, with Gemini only, a
  90-second audio clip) when you ask for video analysis, and one screenshot when
  you ask for screen watch after turning on its consent switch.
- During a Gemini Live Call, microphone audio is streamed to Google for live
  speech-to-speech processing. This is separate from ordinary text chat. With a
  configured Worker WebSocket relay, audio and Live protocol frames pass through
  that Cloudflare Worker in transit; without the relay, the app connects directly
  to Google. The Worker source forwards frames and does not define an app-owned
  conversation database, but Cloudflare account, network and service logging or
  processing may still apply under the deployer's Cloudflare settings and terms.
- If you turn on **Live Call session continuity** in Voice settings, the app
  requests Gemini session resumption. Google may retain a resumable cache of
  text/audio prompts and model outputs so a brief disconnection can continue
  the same session. This option is off by default. Resumption is best-effort,
  not seamless: AETHER does not replay audio frames missed during the network
  interruption, so part of a spoken turn may be lost. Turn it off to avoid
  enabling that session-resumption cache; reconnects then start a fresh session
  and may lose some prior call context.
- If you save a voice key (ElevenLabs or Gemini), the reply text is sent to
  that voice service to make speech. The phone's own text-to-speech stays
  offline.
- If you turn on Telegram updates, your reminder and report messages go to
  Telegram (api.telegram.org).
- If you save a payment API key (Stripe), invoice or payment requests use it
  only when you ask.

The selected AI provider's privacy policy applies to the data it receives. The
optional Worker operator and Cloudflare's applicable service terms also matter
when relay mode is used. The shipped Worker code forwards Live frames and does
not write conversation content to an app-defined persistent database; this is
not a guarantee that Cloudflare performs no operational processing or logging.
AETHER has no analytics, ads or crash-reporting service in this source tree.

### 3. What AETHER does not do

- It does not create accounts, sign in, or upload a website for you.
- It does not post, send, call, pay or change other apps without your "yes" on
  the confirmation card.
- It does not read or type into password fields, and it blocks banking and
  payment apps.
- It does not record calls, answer calls, or speak inside a call. Android
  blocks that. It can announce the caller (if you allow it), send one SMS after
  a missed call (only if you turn that on), and save call notes.
- It does not clone voices. A cloned voice ID from your own ElevenLabs account
  is used only if you paste it.

### 4. Permissions and what they are used for

Each permission is asked only when you turn on the feature that needs it.

- Microphone: voice chat, wake-by-name, live calls. Live-call audio is streamed
  to the selected live provider; optional session continuity is described above.
- Camera: `look_camera` photo questions, and photos you pick.
- Contacts: calling or messaging by name.
- Phone state, Call log, SMS: announce caller, missed-call auto-SMS (off by
  default), and call notes.
- Display over other apps: floating button, edge glow, confirmation card over
  other apps.
- Accessibility: read screen, tap, type, browser helper, video controls, screen
  watch, Termux helper. Used only when you ask.
- Notifications: reminders, daily report, agent updates, floating button notice.
- Battery optimization exemption: keeps reminders and wake-by-name on time.
- Installed apps list: open apps by name and build the phone profile.
- Termux (optional, off by default): sends one shell command you approved. It
  runs on your phone; AETHER cannot read its output.

### 5. Keeping and deleting data

- Data stays on the phone until you delete it. Clear app storage in Android
  Settings to remove everything on the phone.
- Delete backup files in `Downloads/AETHER/` to remove copies.
- To remove a key from a provider, delete it in that provider's dashboard.
- You can clear the API key in Settings at any time.

### 6. Children and other users

AETHER is a personal tool for its owner. It is not directed at children.

### 7. Changes and contact

This policy is in the app project as `PRIVACY.md` and is also summarized in
Settings > Privacy. Public link: https://aether-privacy-foxlbg.freebuff.site/
If you change the app, update this file and publish it again. For questions
about this policy, contact the app owner, Yasin.

---

## বাংলা

### ১. যা আপনার ফোনেই থাকে

এগুলো শুধু ফোনের অ্যাপের নিজস্ব স্টোরেজে সেভ থাকে (Android Keystore-এর চাবি
দিয়ে এনক্রিপ্ট করা):

- আপনার সেটিংস: বেছে নেওয়া প্রোভাইডার, মডেল, base URL, ভাষা, পার্সোনা, ভয়েস,
  ওয়েক আর কলের অপশন, পেমেন্ট তথ্যের লেখা, আর আপনার API কী (OpenRouter,
  OpenAI, Anthropic, কাস্টম প্রোভাইডার, ElevenLabs, Gemini, Telegram বট টোকেন
  আর চ্যাট আইডি)।
- চ্যাট ইতিহাস, এজেন্টের তালিকা, এজেন্টের শেখা কথা, নির্দেশনার প্রস্তাব,
  ক্লায়েন্টের তালিকা, কল নোট আর দৈনিক লগ।
- নাম ধরে ডাকার জন্য ভয়েস এনরোল করলে একটি ভয়েস প্রিন্ট (একটি গড় পিচ সংখ্যা,
  রেকর্ডিং নয়)।
- ব্যাকআপ `Downloads/AETHER/`-এ সাধারণ JSON ফাইল, শুধু আপনি ব্যাকআপ চাপলে লেখা
  হয়। "কী রাখুন" বন্ধ থাকলে (ডিফল্ট) ব্যাকআপে কোনো API কী থাকে না। ফাইলগুলো
  আপনার নিয়ন্ত্রণে; দরকার না হলে মুছে দিন।

### ২. যা আপনার বেছে নেওয়া AI প্রোভাইডারে যায়

AETHER আপনার সেটিংসে বেছে নেওয়া AI প্রোভাইডারের সঙ্গে সরাসরি সংযোগ করতে পারে।
ঐচ্ছিক AETHER Cloudflare Worker backend configure করে ব্যবহার করলে কিছু Live Call
তথ্য Google-এ পৌঁছানোর আগে ওই Worker দিয়ে relay হয়:

- আপনার মেসেজ আর প্রসঙ্গের জন্য দরকারি সাম্প্রতিক চ্যাট ইতিহাস।
- আপনি এমন কাজ বললে যা স্ক্রিন বা অন্য অ্যাপ পড়ে (যেমন স্ক্রিন পড়া, সোশ্যাল
  কাজ, ব্রাউজার সহায়তা), তখনই সেই লেখা।
- `look_camera` দিয়ে তোলা ছবি, ভিডিও বিশ্লেষণে ভিডিওর ফ্রেম (শুধু Gemini-তে
  ৯০ সেকেন্ডের শব্দের ক্লিপ), আর স্ক্রিন ওয়াচের সম্মতি সুইচ চালু করে বললে একটি
  স্ক্রিনশট।
- Gemini Live Call চলাকালে মাইক্রোফোনের অডিও লাইভ প্রসেসিংয়ের জন্য Google-এ
  পাঠানো হয়। Worker WebSocket relay ব্যবহার করলে অডিও ও Live protocol frame
  Cloudflare Worker-এর মধ্য দিয়ে যায়; relay বন্ধ থাকলে অ্যাপ সরাসরি Google-এ
  সংযোগ করে। Worker source frame forward করে এবং অ্যাপের নিজস্ব persistent
  conversation database-এ সেগুলো লেখে না; তবে deployer's Cloudflare settings ও
  terms অনুযায়ী Cloudflare-এর operational processing বা logging হতে পারে।
- Voice settings-এ **Live Call session continuity** চালু করলে আগের সেশন পুনরায়
  চালু করার জন্য Google টেক্সট/অডিও prompt ও তৈরি উত্তর সাময়িকভাবে cache করে
  রাখতে পারে। এটি best-effort, seamless নয়: নেটওয়ার্ক বিচ্ছিন্নতার সময় হারানো
  audio frame AETHER আবার পাঠায় না, তাই কথার কিছু অংশ হারাতে পারে। এই অপশন
  ডিফল্টে বন্ধ। বন্ধ থাকলে reconnect নতুন session দিয়ে হয় এবং আগের কথার কিছু
  context হারাতে পারে।
- ভয়েস কী (ElevenLabs বা Gemini) সেভ করলে কথা বানানোর জন্য উত্তরের লেখা সেই
  ভয়েস সার্ভিসে যায়। ফোনের নিজের TTS অফলাইনেই থাকে।
- Telegram আপডেট চালু করলে রিমাইন্ডার আর রিপোর্টের মেসেজ Telegram-এ
  (api.telegram.org) যায়।
- পেমেন্ট API কী (Stripe) সেভ করলে আপনি বললেই ইনভয়েস বা পেমেন্ট অনুরোধে
  সেটি ব্যবহার হয়।

AI প্রোভাইডার যে তথ্য পায় তার জন্য তার নিজস্ব গোপনীয়তা নীতি খাটে। Worker
relay ব্যবহার করলে Worker operator এবং Cloudflare-এর প্রযোজ্য terms-ও গুরুত্বপূর্ণ।
এই source-এর Worker Live frame forward করে, কিন্তু অ্যাপের নিজস্ব persistent
conversation database-এ কথোপকথন লেখে না; এটি Cloudflare-এর operational processing
বা logging না হওয়ার নিশ্চয়তা নয়। এই source tree-তে AETHER-এর analytics, বিজ্ঞাপন
বা crash-reporting service নেই।

### ৩. AETHER যা করে না

- আপনার হয়ে অ্যাকাউন্ট খোলে না, লগইন করে না, ওয়েবসাইট আপলোড করে না।
- নিশ্চিতকরণ কার্ডে আপনার "হ্যাঁ" ছাড়া অন্য অ্যাপে পোস্ট, পাঠানো, কল, পেমেন্ট
  বা পরিবর্তন করে না।
- পাসওয়ার্ডের ঘর পড়ে না বা লেখে না, আর ব্যাংকিং ও পেমেন্ট অ্যাপে কাজ করে না।
- কল রেকর্ড করে না, কল ধরে না, কলে কথা বলে না (Android বাধা দেয়)। চাইলে
  কলারের নাম বলতে পারে, চালু করলে মিসড কলে একটি SMS পাঠাতে পারে, কল নোট রাখতে
  পারে।
- ভয়েস ক্লোন করে না। নিজের ElevenLabs অ্যাকাউন্টের ক্লোন করা ভয়েস আইডি বসালে
  তবেই সেটি ব্যবহার হয়।

### ৪. অনুমতি ও সেগুলোর ব্যবহার

যে কাজের জন্য দরকার, সেটি চালু করলেই কেবল সেই অনুমতি চাওয়া হয়।

- মাইক্রোফোন: ভয়েস চ্যাট, নাম ধরে ডাকা, লাইভ কল।
- ক্যামেরা: `look_camera` ছবির প্রশ্ন আর আপনি বেছে নেওয়া ছবি।
- কন্টাক্ট: নাম ধরে কল বা মেসেজ।
- ফোন স্টেট, কল লগ, SMS: কলারের নাম বলা, মিসড কলে স্বয়ংক্রিয় SMS (ডিফল্টে
  বন্ধ), কল নোট।
- অন্য অ্যাপের ওপর দেখানো: ফ্লোটিং বাটন, এজ প্লো, অন্য অ্যাপের ওপর নিশ্চিতকরণ
  কার্ড।
- Accessibility: স্ক্রিন পড়া, ট্যাপ, টাইপ, ব্রাউজার সহায়তা, ভিডিও নিয়ন্ত্রণ,
  স্ক্রিন ওয়াচ, Termux সহায়তা। আপনি বললেই ব্যবহৃত হয়।
- নোটিফিকেশন: রিমাইন্ডার, দৈনিক রিপোর্ট, এজেন্টের খবর, ফ্লোটিং বাটনের নোটিশ।
- ব্যাটারি অপটিমাইজেশন বাদ: রিমাইন্ডার আর নাম ধরে ডাকা সময়মতো চালু রাখতে।
- ইনস্টল করা অ্যাপের তালিকা: নাম ধরে অ্যাপ খোলা আর ফোনের প্রোফাইল বানানো।
- Termux (ইচ্ছা হলে, ডিফল্টে বন্ধ): আপনি অনুমোদন করা একটি শেল কমান্ড পাঠায়। তা
  আপনার ফোনে চলে; AETHER তার ফলাফল পড়তে পারে না।

### ৫. তথ্য রাখা ও মুছে ফেলা

- আপনি মুছ না দেওয়া পর্যন্ত তথ্য ফোনেই থাকে। ফোনের সব তথ্য মুছতে Android
  সেটিংস থেকে অ্যাপের স্টোরেজ পরিষ্কার করুন।
- কপি মুছতে `Downloads/AETHER/`-এর ব্যাকআপ ফাইল মুছে দিন।
- প্রোভাইডার থেকে কী মুছতে প্রোভাইডারের ড্যাশবোর্ড থেকে মুছে দিন।
- সেটিংস থেকে যেকোনো সময় API কী মুছে ফেলা যায়।

### ৬. শিশু ও অন্য ব্যবহারকারী

AETHER তার মালিকের ব্যক্তিগত টুল। এটি শিশুদের জন্য নয়।

### ৭. পরিবর্তন ও যোগাযোগ

এই নীতি অ্যাপ প্রজেক্টে `PRIVACY.md` ফাইলে আছে আর সেটিংস > গোপনীয়তায় সংক্ষেপে
দেখানো আছে। পাবলিক লিংক: https://aether-privacy-foxlbg.freebuff.site/
অ্যাপ বদলালে এই ফাইল হালনাগাদ করে আবার প্রকাশ করুন। এই নীতি নিয়ে প্রশ্ন থাকলে
অ্যাপের মালিক ইয়াসিনের সঙ্গে যোগাযোগ করুন।
