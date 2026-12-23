# ULTRON NEXUS

**OpenUltron** (সিকিউরিটি, Pilot সেফটি, Voice ID, Owner Lock, লোকাল-ফার্স্ট আর্কিটেকচার) এবং **Ultron-main** (Action Registry, Project Cerebro নলেজ গ্রাফ, Project Prometheus সেলফ-ইভোলিউশন, Chronos, Network Auditor, Undo স্ট্যাক) — এই দুটি প্রজেক্টকে একত্রিত করে তৈরি একটি **হালকা, জিরো-ডিপেন্ডেন্সি Python CLI + লোকাল ওয়েব HUD অ্যাপ**।

এটি Termux/Android Python 3.14-এ কোনো অতিরিক্ত `pip` বা `pkg` ইনস্টল ছাড়াই সরাসরি চলে (এবং Windows/macOS/Linux-এও সমানভাবে কাজ করে)।

## দ্রুত চালু করুন (Quick Start)

### ১. ওয়েব HUD ড্যাশবোর্ড (ডিফল্ট)
```bash
cd /data/user/0/ai.antigem/files/home/projects/ultron-nexus
python3 run.py
```
এরপর ব্রাউজারে খুলুন: `http://127.0.0.1:8765`

### ২. ইন্টার‍্যাক্টিভ Python CLI
```bash
python3 run.py cli
```

### ৩. সিস্টেম স্ট্যাটাস JSON
```bash
python3 run.py status
```

## কী কী যুক্ত করা হয়েছে

- **Hybrid AI Router (`ultron_nexus/brain/llm.py`)**: Gemini, NVIDIA Nemotron, OpenRouter (`:free`), লোকাল Ollama এবং অফলাইন ফলব্যাক। ক্লাউডে পাঠানোর আগে সিক্রেট অটো-রিড্যাক্ট হয়।
- **Security & Privacy Shield (`ultron_nexus/security/`)**:
  - `CredentialStripper`: API key (`sk-`, `AIza`, `nvapi-`, `ghp_`, Telegram token), private key, OTP ও Luhn-valid কার্ড নম্বর লুকিয়ে ফেলে।
  - `InjectionScanner`: Prompt override, jailbreak, shell/code injection, exfiltration শনাক্ত করে ব্লক করে।
  - `OwnerLock`: লোকাল `owner.key` দিয়ে `prometheus_evolve` ও কনফিগ পরিবর্তন সুরক্ষিত রাখে।
  - `Audit Log` (SQLite) + `Confirmation Gate` + `Undo Stack` (depth 10)।
- **Voice Assistant & HUD (`ultron_nexus/web/`)**:
  - ক্যানভাসে **Crimson Neural Orb** ও **Sentinel Humanoid Wireframe** সুইচ করা যায় (`orb mode` / `humanoid mode`)।
  - ব্রাউজার-নেটিভ Web Speech STT/TTS, Wake Word টগল (`Ultron`, `Hey Ultron`, `আলট্রন`) এবং Web Audio spectral **Voice ID Owner Lock**।
- **Project Cerebro (`ultron_nexus/memory/cerebro.py`)**: পিওর-Python (NumPy ছাড়াই) SQLite Knowledge Graph, TF-IDF cosine RAG, Notes, Reminders ও Chat History।
- **Project Prometheus (`ultron_nexus/actions/prometheus.py`)**: AST ও সিকিউরিটি চেক (`os.system`, `eval`, `exec`, `shell=True` ব্লকড) করে নতুন টুল কম্পাইল ও হট-লোড করে।
- **Pilot Engine (`ultron_nexus/pilot/pilot_engine.py`)**: টাস্ক প্ল্যানার, পাসওয়ার্ড/কার্ড টাইপিং রিফিউজাল, কনফার্মেশন গেট, ও **Esc×2** ইমারজেন্সি স্টপ।
- **Telegram Bridge (`ultron_nexus/integrations/telegram_bot.py`)**: stdlib long-polling বট (অনুমোদিত chat ID হোয়াইটলিস্টসহ)।
- **Tool Catalog (`ultron_nexus/actions/catalog.py`)**: ১৯টি সরাসরি সচল নেটিভ টুল + ৪৫টি ইউনিফাইড ক্যাটালগ এন্ট্রি (ঐচ্ছিক ডেস্কটপ এক্সট্রাগুলোর স্ট্যাটাসসহ)।

## টেস্ট চালানো
```bash
python3 -m unittest discover -s tests -v
```
