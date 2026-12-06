# MAHANAIM CAM — Quick Start Guide (For Church Volunteers)

Turn any Android phone into a crisp, watermark-free wireless camera for your church's Windows laptop and OBS Studio in 3 minutes.

---

## Step 1: Install on Your Windows Laptop
1. Download **`MAHANAIM-CAM-Setup-1.0.0.exe`** (or **`MAHANAIM-CAM-Portable-1.0.0.exe`** if you don't want to install anything).
2. Double-click the file to install.
   - If Windows SmartScreen asks *"Windows protected your PC"*, click **More info** → **Run anyway**.
   - If Windows Firewall asks for network access, tick **Private networks** and click **Allow access**.
3. Open **MAHANAIM CAM** from your Desktop shortcut. A **QR code** will appear on the left.

---

## Step 2: Install on Your Android Phone
1. Copy **`MAHANAIM-CAM-1.0.0.apk`** to your Android phone (via USB, WhatsApp, or download link) and tap it to install.
   - If Android asks to allow installing from this source, tap **Settings → Allow** and continue.
2. Make sure your phone and Windows laptop are on the **same Wi-Fi** (or connected via the phone's **Mobile Hotspot** or **USB Tethering**).
3. Open **MAHANAIM CAM** on your phone, tap **Scan Desktop QR**, and point it at the QR code on your laptop.
4. Your live camera feed will appear on the laptop immediately!

---

## Step 3: Add the Camera to OBS Studio
Choose whichever option you prefer:

### Option A — Browser Source (Recommended · Best Quality + Automatic ON AIR Light)
1. In **MAHANAIM CAM** on your laptop, click **Copy Browser URL** (under **OBS & Virtual Cam**).
2. In **OBS Studio**, click **`+`** under Sources → **Browser** → click **OK**.
3. Paste the URL (`http://localhost:8766?fit=cover&bg=transparent`).
4. Set **Width** to `1920` and **Height** to `1080`, then click **OK**.
5. *Bonus:* Whenever you switch to this scene in OBS, your phone's screen border automatically glows red (**ON AIR**) so the camera operator knows they are live!

### Option B — Media Source (Like DroidCam HTTP Video)
1. In **MAHANAIM CAM**, click **Copy Media Source URL** (`http://localhost:8766/video`).
2. In **OBS Studio**, click **`+`** → **Media Source** → uncheck **Local File** → paste the URL into **Input** → click **OK**.

---

## Handy Tips for Sunday Services
- **Dark Sanctuary Mode:** Tap **`☾ DIM`** on the phone to black out the screen while streaming — saves battery and prevents distracting light in a dark hall. Tap anywhere to wake.
- **Remote Camera Control:** You don't need to touch the tripod! Use the **Phone camera** panel on the laptop to zoom, flip camera, turn on torch, change 720p/1080p, adjust exposure/white balance, or **click anywhere on the laptop video to focus the phone**.
- **Battery & Heat:** Keep an eye on the battery % and temperature shown under **Connected Device** on the laptop.
- **Recording & Photos:** Click **Record** to save a `.webm` video or **Snapshot** to grab a `.png` photo anytime.
