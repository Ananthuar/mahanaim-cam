# MAHANAIM CAM — Complete Step-by-Step User Guide

**Turn any Android phone into a clear wireless camera for your church's laptop and OBS Studio — featuring minimal Mahanaim Gospel Ministries branding on the live stream.**
*No technical background needed. No internet data used during streaming. 100% free.*

---

## Before You Start — What You Need
- **1 Android phone** (Android 8.0 or newer)
- **1 Windows laptop** (Windows 10 or Windows 11) — *(Linux is also supported)*
- **A way to connect them together** (pick any one):
  - Same Wi-Fi network (church Wi-Fi), **OR**
  - Your phone's Mobile Hotspot (uses **zero** mobile data because video stays local!), **OR**
  - A regular USB charging cable (using Android **USB Tethering**)

---

## Step 1: Download the Files

Open the official **Releases page**:
👉 **https://github.com/Ananthuar/mahanaim-cam/releases/latest**

Or use the **direct download links** below:

| Device | Which file to download | Direct Download Link |
|---|---|---|
| **Windows Laptop** *(Recommended)* | **Windows Installer** — installs like a normal app and creates a Desktop icon | [Download MAHANAIM-CAM-Setup-1.0.0.exe](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-Setup-1.0.0.exe) |
| **Windows Laptop** *(No-install option)* | **Windows Portable** — runs directly without installing (great for USB sticks) | [Download MAHANAIM-CAM-Portable-1.0.0.exe](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-Portable-1.0.0.exe) |
| **Android Phone** | **Android App (`.apk`)** — download directly on your phone's browser | [Download MAHANAIM-CAM-1.0.0.apk](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-1.0.0.apk) |
| **Linux PC** *(Optional)* | **Linux AppImage** — make executable and double-click to run | [Download MAHANAIM-CAM-1.0.0.AppImage](https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-1.0.0.AppImage) |

---

## Step 2: Install on Your Windows Laptop (2 minutes)

1. Open your **Downloads** folder on the Windows laptop.
2. Double-click **`MAHANAIM-CAM-Setup-1.0.0.exe`**.
3. **If a blue box says *"Windows protected your PC"*:**
   *(This happens for all free open-source apps that don't pay Microsoft for a publisher certificate — it is safe.)*
   - Click **`More info`** (under the message text).
   - Click the **`Run anyway`** button that appears at the bottom.
4. Wait ~10 seconds — MAHANAIM CAM will install automatically, place a **MAHANAIM CAM** icon on your Desktop, and open right away.
5. **If a popup says *"Windows Defender Firewall has blocked some features of this app"*:**
   - **Important:** Make sure **Private networks** is checked (you can check **Public networks** too if your church Wi-Fi is marked Public).
   - Click **`Allow access`**.
   *(If you accidentally click Cancel, the phone will not be able to reach the laptop — see Troubleshooting below.)*

When it opens, you will see a **QR Code** on the left side of the screen. Leave the app open!

---

## Step 3: Install on Your Android Phone (2 minutes)

1. **Get the `.apk` file onto your phone** (easiest way: open this link directly in Chrome on your phone):
   👉 https://github.com/Ananthuar/mahanaim-cam/releases/download/v1.0.0/MAHANAIM-CAM-1.0.0.apk
   *(Or download it on the laptop and send it to your phone via USB cable or WhatsApp/Telegram.)*
2. If Chrome says *"File might be harmful"*, tap **`Download anyway`**.
3. Once downloaded, tap **`Open`** (or open your phone's **Files / My Files → Downloads** folder and tap **`MAHANAIM-CAM-1.0.0.apk`**).
4. **If Android says *"For your security, your phone currently isn't allowed to install unknown apps from this source"*:**
   - Tap **`Settings`**.
   - Turn ON **`Allow from this source`**.
   - Tap the **Back** arrow, then tap **`Install`**.
5. Once installed, tap **`Open`**.

---

## Step 4: Connect Your Phone & Laptop Together

First, make sure both devices can talk to each other using **one** of these 3 methods:

### Method 1: Same Wi-Fi (Easiest for most churches)
- Connect both your **Android phone** and **Windows laptop** to the **exact same Wi-Fi network**.

### Method 2: Phone Mobile Hotspot (Best when there is no Wi-Fi!)
- Turn on **Mobile Hotspot** on your Android phone (you can even turn Mobile Data OFF if you want — **zero internet data is used**).
- Connect your Windows laptop to your phone's hotspot Wi-Fi.
- In MAHANAIM CAM on the laptop, click the **`↻`** (refresh) icon next to **Connection manager** so the new IP address appears.

### Method 3: USB Cable (Most reliable + charges phone during long services!)
1. Plug your Android phone into the Windows laptop with a USB data cable.
2. On your phone, go to **Settings → Network & internet (or Connections) → Hotspot & tethering → turn ON `USB tethering`**.
3. On your Windows laptop inside MAHANAIM CAM, click the **`↻`** (refresh) button next to **Connection manager**.
4. If a **NETWORK INTERFACE** dropdown appears on the left, select the new USB address (usually starts with `192.168.42.x` or `192.168.x.x`).

---

## Step 5: Pair Phone to Laptop (10 seconds)

1. Open **MAHANAIM CAM** on your Android phone.
2. Tap the teal **`Scan Desktop QR`** button.
3. When Android asks *"Allow MAHANAIM CAM to take pictures and record video?"*, tap **`While using the app`**.
4. Point your phone camera at the **QR Code** shown on the left side of the laptop screen.
5. **Done!** Your phone will automatically switch into **Live Camera Studio**, and your live camera picture will appear on the laptop monitor!

> **What if the QR code doesn't scan?**
> Look under **DESKTOP ADDRESS** on the laptop (for example `192.168.1.25`). Type that number into the **DESKTOP ADDRESS** box on your phone and tap **`Connect to Desktop`**.
> *(Next Sunday, your phone remembers the last address — just tap **Connect to Desktop** without scanning again!)*

---

## Step 6: Add the Camera into OBS Studio

Make sure **MAHANAIM CAM** is open and showing your live camera on the laptop, then open **OBS Studio**.

### Option 1: Browser Source *(Recommended — Sharpest Quality + Automatic ON AIR Red Light)*
1. In **MAHANAIM CAM** (right sidebar under **OBS & Virtual Cam**), click **`Copy Browser URL`**.
   *(It copies `http://localhost:8766?fit=cover&bg=transparent`.)*
2. In **OBS Studio**, look at the **Sources** box at the bottom and click **`+`**.
3. Choose **`Browser`**, give it a name like `Church Phone Cam`, and click **`OK`**.
4. In the **URL** box, paste what you copied (`Ctrl + V`).
5. Change **Width** to **`1920`** and **Height** to **`1080`**.
6. Click **`OK`**.
7. If the video doesn't fill the OBS canvas, click on the video in OBS and press **`Ctrl + F`** (*Fit to screen*).

> **Why Option 1 is awesome for churches:**
> Whenever you switch to this scene in OBS Studio, **your phone's screen border automatically turns bright red (`ON AIR`)** so the camera volunteer knows they are live! When you switch to another scene (like lyrics or slides), the red light turns off automatically.

### Option 2: Media Source *(Alternative — works just like DroidCam HTTP video)*
Use this if you ever prefer a standard OBS Media Source:
1. In **MAHANAIM CAM** (under **OBS & Virtual Cam**), click **`Copy Media Source URL`**.
   *(It copies `http://localhost:8766/video`.)*
2. In **OBS Studio**, click **`+`** under Sources → choose **`Media Source`** → click **`OK`**.
3. **Uncheck** the box that says **`Local File`**.
4. Paste `http://localhost:8766/video` into the **`Input`** box and click **`OK`**.

### Option 3: Want to Use It in Zoom, Google Meet, or Microsoft Teams?
1. Add MAHANAIM CAM to OBS Studio using Option 1 above.
2. In OBS Studio's bottom-right **Controls** panel, click **`Start Virtual Camera`**.
3. Open Zoom / Google Meet / Teams and choose **`OBS Virtual Camera`** as your webcam!

*(On Linux, MAHANAIM CAM also includes a built-in **Start Virtual Cam** button using `v4l2loopback` — click **Setup guide** inside the app for the 1-line command.)*

---

## Step 7: Handy Features for Sunday Services

You can control almost everything **from the laptop** without walking over to touch the phone on the tripod!

### From the Laptop (Desktop Studio)
- **Click to Focus:** Click anywhere on the live video monitor on your laptop — a gold ring appears and the phone focuses right on the pastor or worship leader!
- **Phone Camera Panel (Right side):**
  - **Rear / Front:** Flip between the phone's back and front camera.
  - **Torch:** Turn the phone's flashlight on/off.
  - **Zoom:** Smooth slider or quick buttons (`1×`, `2×`, `3×`, `5×`).
  - **Resolution & FPS:** Choose `480p`, `720p`, or `1080p` and `24` / `30` / `60 FPS`.
  - **Exposure (EV) & AE Lock:** Brighten/darken the stage and lock exposure so bright LED screens don't make the picture flicker dark and bright!
  - **White Balance:** Match warm church lights (`Tungsten`, `Fluorescent`, `Daylight`, `Cloudy`, or `Auto`) and lock it with **WB Lock**.
  - **Low-Light & EIS:** Turn on **Low-Light** for dimly lit halls, or **EIS** for smoother handheld shots.
  - **Orientation Lock:** Lock to `Landscape` so a tilted tripod never flips the video sideways.
- **Church Stream Logo (Right side under Video adjust):** Your **Mahanaim Gospel Ministries** logo appears automatically in the corner of the live stream, OBS Studio output, recordings, and snapshots. You can move it between corners (`Bottom-R`, `Top-R`, `Bottom-L`, `Top-L`), pick `Minimal / Medium / Large`, adjust opacity, or toggle the light frosted backdrop pill.
- **Quick Actions (Bottom Center):**
  - **Record:** Save the sermon directly to a `.webm` video file on your laptop.
  - **Snapshot:** Save a crisp `.png` photo straight from the live camera.
  - **Clean feed / Open Projector:** Opens a clean full-screen video window for a church projector or second monitor.
  - **Mirror H / Flip V / Rotate 90° / Framing Grid:** Line up the pulpit perfectly with the rule-of-thirds grid.
- **ON AIR Button (Top Right):** Manually light up the red **ON AIR** border on the phone anytime.
- **Phone Health Monitor (Bottom Left):** Shows your phone's live **battery %** and **temperature (°C)** so you know before it gets too low or warm.

### On the Android Phone
- **Dark Sanctuary Mode (`☾ DIM` button at top right):** Turns the phone screen completely dark while keeping the camera streaming — **saves lots of battery** and stops the phone from glowing in a dark church! Tap anywhere on the black screen to wake it up.
- **Pinch to zoom & Tap to focus** directly on the phone preview.
- **`GRID` button** on the preview toggles a framing guide.

---

## Troubleshooting (Common Questions)

### 1. Phone scans the QR code, says "Connecting...", and then fails
- **Check Wi-Fi:** Make sure the phone and laptop are on the **exact same Wi-Fi** (not one on church Wi-Fi and the other on mobile data).
- **Check Windows Firewall:** On Windows, open **Start → Windows Defender Firewall → Allow an app or feature through Windows Defender Firewall → Change settings** → find **`MAHANAIM CAM`** and check **both Private and Public** → click **OK**.
- **Multiple networks (VPN / VirtualBox / Hotspot):** On the laptop's left panel, check if there is a **NETWORK INTERFACE** dropdown and try selecting your Wi-Fi IP (usually starts with `192.168.x.x`), then scan the updated QR code.

### 2. Video appears on the laptop, but OBS shows a waiting screen or blank box
- Double-check that **MAHANAIM CAM** is still open on the laptop (don't close it — you can minimize it, or leave it open in the background).
- In OBS, right-click the **Browser Source** → **Properties** → click **`Refresh cache of current page`**.

### 3. Video looks choppy or lags over church Wi-Fi
- Switch quality from **1080p** to **720p** (still super sharp for livestreams and uses half the Wi-Fi bandwidth!).
- Or switch to **USB Tethering** (Step 4, Method 3) or **Phone Mobile Hotspot** (Method 2) — church Wi-Fi gets congested when hundreds of people are in the sanctuary.

### 4. Phone battery drains fast or phone gets warm
- Tap **`☾ DIM`** on the phone to turn off the display while streaming.
- Plug the phone into a power bank or USB cable (USB Tethering charges while streaming!).
- Keep the phone out of direct stage spotlights and use **720p @ 30 FPS** for 2+ hour services.

---

*Built with love for churches & creators — **MAHANAIM CAM** (`Your Phone. Your Camera. Your Church.`)*
