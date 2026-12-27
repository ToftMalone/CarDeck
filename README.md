# CarDeck 🚗

**CarDeck is the Android app that reads what your car has to say.**
Plug a small OBD2 adapter into the diagnostic port, open the app, and see live RPM, speed, temperatures, boost pressure, fuel level…
along with the history of all your trips, including their fuel consumption and cost.

Free, no account, and your data stays on your phone. Available in English, French, German, Russian and Spanish.

> 🧑‍🔧 **A personal project.** CarDeck is built for my own cars and for the ones I get my hands on, mostly to explore and understand them.
> It isn't meant to become a popular app or one for everyone: there are plenty of OBD apps out there, and this one simply does what I need.
> It's shared as is, in case it's useful to someone, with no promise of support or of new vehicles.

📥 [Download the latest APK](https://github.com/ToftMalone/CarDeck/releases/latest) (Android 8.0 or newer).

## What CarDeck does

### 📊 Dashboard
Two live dashboards, switched with one tap:
- **Standard**: speed, RPM, coolant and oil temperature, fuel level, fuel consumption.
- **Sport**: intake air temperature, manifold and boost pressure (in bar), ignition advance.

### 📟 OBD2 data
Every engine value your vehicle provides, sorted by category, along with the state of the link to the adapter.
The list stays visible even when the adapter is disconnected (values show up as soon as it connects). The page tells an adapter problem
from a car problem: adapter not connected (with the reason), looking for the ECU, no answer from the car, or ignition off. While the
Explorer, the terminal or a diagnosis is using the adapter, it says so instead of showing old values.

**OBD terminal** (button on this page): type a command, such as `0904` (CAL ID), `0906` (CVN) or an adapter command such as `ATRV`.
CarDeck shows the raw answer of each module, and its meaning when it is known (VIN, CAL ID, CVN, fault codes, standard values, refusals).
Only AT commands and the read services 01, 02, 03, 06, 07, 09 and 0A are sent (never 04, which clears fault codes). The time-stamped log
can be copied or exported. While you use it, CarDeck pauses its other readings, then
resets the adapter when you leave the page. What you share has the VIN masked.

**Continuous reading**: as long as the ignition is on, CarDeck reads the data all the time, whether the screen is open or not,
each at its own pace.

| Pace | Data |
|---|---|
| ⚡ **Every round** | Speed, RPM, engine load, ignition advance, manifold pressure, air flow, throttle, barometric pressure |
| 🔁 **1 round in 3** | Absolute load; demanded, actual and friction torque; coolant, intake and manifold surface temperatures; relative throttle, B, C and commanded; short and long term fuel trims (banks 1 and 2); commanded air-fuel ratio; fuel and fuel rail pressures; injection timing; fuel rate; fuel per cylinder; oxygen sensors; EVAP purge |
| 🐢 **1 round in 6** | Fuel level, ethanol content, outside temperature, odometer, engine run time, distance with the warning light on, oil temperature |
| 👂 **Every 1 to 5 minutes** | What CarDeck can only get by listening to the CAN bus: odometer (every minute), fuel level (% and estimated litres) and outside temperature (every 5 minutes) on the Swift Sport, outside temperature (every 5 minutes) on the Picanto. Also read when a trip starts. While it listens, nothing else can be read |

Only these values are read, and only if your car provides them. Instant fuel consumption, manifold pressure in bar, and a trip's fuel
consumption and cost are **calculated** from these measurements. A diesel runs with a lot of excess air, so its air flow alone says
nothing about its consumption: without its fuel rate (or a measured air-fuel ratio), CarDeck shows no consumption rather than a wrong one.

**Explorer** (tile on the home screen): a single button that adapts to the car when you start it, for **every car**
and **read-only** (only read services are sent: never clearing, writing, actuator control or unlocking; the airbags, addresses
7F1 / 7F9, are never queried):
- 🅿️ **stationary, full scan**: searches every module on 11-bit CAN (from 0x600 to 0x7FF, whatever their response address), on 29-bit
  CAN and on the K-line (including modules that wake at one address but expect another one in their messages, like the VW MK60
  ABS: 03 → 28); identification (part numbers, system names), KWP `21xx` manufacturer data blocks, memory reads, CAN bus map,
  then **every** `22xxxx` identifier of each module that supports service 22 (UDS, and KWP2000 modules that accept it too), in one
  go (several hours), fault codes before / after. If interrupted, it resumes where it stopped.
  On a Hyundai or Kia, the instrument cluster (`22B0xx`, where mileage and fuel may be) comes early, and its result stays on screen.
  **Nothing is concluded from silence alone**: before noting "nothing found", CarDeck checks that the car still answers; with the
  ignition off, it stops and keeps its place. After an adapter hiccup, the same step carries on. Answers that could not be read
  (module asking for more time, lost frames) are retried, then listed in the report and asked again at the next scan. A module that
  stays silent to service 22 is reported as silent instead of being scanned for hours.
  **Fault codes from every module**: each module found, on every bus, is sent every known request (UDS `19 02` with several
  status masks, KWP2000 `18` and `13`) until one is accepted; the accepted request is kept, and UDS modules also give the full
  list of codes they can store (`19 0A`). The report lists the codes per module with their meaning;
- 🚗 **while driving, recording**: OBD values, manufacturer blocks (and new blocks discovered on the way) and bus traffic, timestamped
  together. It stops when you ask or when the ignition is switched off. At the end, every byte (and pair of bytes, in both orders,
  signed or not) of the blocks and bus frames is compared with the OBD values measured at the same moment over the whole drive:
  counters are set aside, the small time lag is searched, and each lead comes with its formula (e.g. `speed ≈ x / 100`), in
  `PISTES.md` and the report. Method adapted from [CANExplorer](https://github.com/AKJ7/CANExplorer) (MIT licence).
- Result: a **report** (modules, live blocks, plain-text answers, refused identifiers, **decoding leads by correlation**,
  **engine maps**) plus all the raw data, to **export** as one file. The results belong to one vehicle: they are deleted with it.

### 🩺 Diagnosis
Reads fault codes (stored, pending, permanent) and freeze frame data, with a built-in code database **translated into the app's
5 languages** (so it works offline): **over 9,300 generic codes** from the SAE J2012 standard: engine and transmission (P0, P2, P3),
body (B0, B3), chassis (C0, C3) and network (U0, U3), hybrid and electric systems included, each with its system and severity. The most
common ones are detailed with a description, possible causes and recommendations. Code search included (by code or by words, in your
language, with or without accents). English titles of the codes beyond P0xxx come from [dtc-database](https://github.com/Wal33D/dtc-database) (MIT licence).
On a **Suzuki**, **over 470 Suzuki-specific codes** (engine, automatic transmission, ABS/ESP®, power steering, radar and emergency
braking, airbags, air conditioning, lighting, keyless entry, immobilizer, cameras, tyre pressure…) replace the generic definitions,
most of them with the detection condition from the Swift Sport ZC33S workshop manual.

**Two levels, for every car**:
- 🩺 **Basic diagnosis**: the usual OBD codes (engine, warning light, freeze frame), in a few seconds.
- 🔬 **Full diagnosis**: every module in the car as well (ABS, airbag, body…), 1 to 2 minutes.

**Clearing faults** after a diagnosis, also in two levels: **basic** (engine OBD codes, warning light, freeze frame) or **full** (every
module that had codes as well). Cleared codes disappear from the app straight away; if a module refuses (engine running, for example),
CarDeck says which one and why, and its codes stay listed. Clearing happens right away or not at all: it is refused while the car is
moving or while the adapter is busy (Explorer, terminal), and never runs later on its own.

**Full diagnosis**: the adapter is reset first, then CarDeck reads the OBD2 codes of every module, also queries the engine module
directly, searches every module on the CAN network (engine, ABS…) and reads the fault codes of each one (UDS and KWP2000). The scan
takes 1 to 2 minutes, but leaves nothing out.

**Every car**: the scan adapts to the detected protocol. On 11-bit CAN (most cars since 2008), it runs the full diagnosis above. On
29-bit CAN, K-Line or J1850 (many older cars), it reads the OBD2 codes and freeze frame data of every module that answers. A code
reported by several modules is listed for each of them.

**✅ Ready for the emissions test?**: CarDeck reads the check engine light and the status of the emissions self-tests the car runs on
its own (catalyst, oxygen sensors, particulate filter, EGR…). After clearing the faults or disconnecting the battery, these tests start
over and the emissions test may fail: CarDeck tells you which ones are not complete, the distance driven since the codes were cleared,
and how to drive so they complete.

**Scan log**: each diagnosis records every question sent to the car and every answer; share it from the Diagnosis screen to
investigate a fault that wasn't found. The car's serial number is masked in it (see below).

### 🗺️ Trips
Open CarDeck (or let it wake up over Bluetooth, see below): the trip starts **on its own** as soon as the engine runs or the car
moves (a hybrid driving on electricity counts too). A stalled engine, start-stop at a red light or a queue doesn't end it. It ends
when the ignition is switched off, when the link to the adapter is lost for 1 minute, or when the engine is off and the car stationary
for 5 minutes. After the first two, CarDeck goes to sleep, without any notification, unless it is on screen. It also goes to sleep
after 5 minutes without a trip, once you leave it. Switching to another vehicle ends the trip in progress: it stays with the car that
made it.
To save battery, the GPS pauses after 20 seconds at a standstill (traffic lights, queues) and starts again as soon as the car moves.
Where there is no GPS position (first seconds of a trip, tunnel, covered car park, location off), the distance comes from the car's
speed. If you turn location on during a trip, the track starts from there. A trip cut short (phone or head unit losing power) is
recovered the next time you open the app, with or without a GPS track.

For each trip: GPS track on an OpenStreetMap map, distance, durations, speeds, **average fuel consumption**, **trip cost** (at the
day's fuel price near the destination, from prix-carburants.gouv.fr, so in France only for now; fuel type chosen per vehicle), plus
the engine data recorded along the way.
Drag the trip panel with your finger to make more room for the map or the data.
You can replay a trip, filter the history by period and **export** a full trip (summary, GPX track, CSV data).
The **history** can also be exported in one go for a spreadsheet (Excel, LibreOffice): one row per trip in the chosen period (date,
times, places, distance, speeds, fuel used, consumption, price, cost) and a total row, handy for mileage expenses.
In the history, a long press on a trip starts **multi-selection**: you can **merge** several trips into one (end to end, track and data
included) or **delete** them.

### ⏱️ Performance
Timed runs using the speed read from the car: **0 to 100 km/h**, **400 m standing start** (with the speed at the line),
**50 to 90 km/h** and **80 to 120 km/h** (rolling start), and **braking from 100 to 0 km/h** (stopping distance and time). While the page is open, CarDeck reads only the speed, as fast as the adapter allows, and the start and
finish are interpolated between two readings; the number of readings per second is shown, as it sets the accuracy. Each successful
run is saved per vehicle with its conditions (outside and intake air temperature, barometric pressure, fuel), and the best result
of each test is kept (shortest distance for braking). Only on a track or a road closed to traffic.

### ⏰ Automatic wake-up
For each vehicle, you choose whether CarDeck wakes up when the phone connects over Bluetooth to your car's head unit, or never
(you then open the app yourself). If CarDeck is already open and waiting for another car, it switches to this one, unless a trip is
being recorded. For the wake-up to work, Android must let CarDeck ignore battery optimisation: the app asks you
when you turn the option on.

### 💾 Backup
All your data (vehicles, trips, diagnoses, settings) can be backed up, then restored, from **Settings → Backup**. First choose the
**Backup location** once: a **folder on the phone** (phone storage, SD card or USB drive) or a **server on your network** (SMB). Then
there are just two buttons: **Back up the data** writes a `CarDeck-date.cdbak` file there, and **Restore a backup** lists the backups
found there, newest first (**Other file…** opens a backup stored elsewhere). Each time you back up, you choose the protection:

- 🔑 **Encrypted with my key**: encrypted (AES-256) with your personal key, no password. The key is created **once** (**My backup
  key**, or at your first encrypted backup) and saved in a small **key file** that you keep apart from your backups. Your phone
  remembers it; on another device, CarDeck asks for the key file to restore. Without it, the backup is unreadable.
- 🔓 **No protection**: plain file, no password. Anyone who gets the file can read all your data, GPS tracks included.

A backup is a snapshot: you can keep using CarDeck meanwhile, and a trip being recorded carries on. The **Explorer** results are not
part of it: after a restore, those of a vehicle that is no longer in the garage are set aside (you can erase them from
**Settings → Backup**) and come back when their vehicle is restored. Restoring and deleting a vehicle are refused while a trip, a
diagnosis or an exploration is in progress.

A modified or damaged encrypted file is rejected on restore. Backups from CarDeck 0.1 to 0.18 that used an older protection
(a key built into the app, a password, or tied to a device) are no longer supported. CarDeck doesn't use Android's automatic backup
(Google Drive) for your data.

#### 🗄️ SMB server (NAS, PC, router)
**Settings → Backup → Backup location → Network server**: enter the server (name or IP address), the **share**, the **folder** (`CarDeck` by default) and your
account. You can also paste the full address as is (`smb://nas/Backups/CarDeck`). The **Test the connection** button checks the login,
the share and write access. Once saved, the server becomes the backup location.

- 🔒 SMB 2 and 3 only (the obsolete SMB 1 isn't supported), NTLM login, **signed exchanges**: a device on the network can neither tamper
  with nor impersonate the server.
- 🔑 The server password is **encrypted with an Android Keystore key**, kept apart from the settings: it is **never written to a
  backup** and a restore never touches it.
- 📶 The phone must be able to reach the server: same Wi-Fi network, or a VPN. Don't expose your SMB server to the Internet.

### 🏠 A garage for several cars
Each car has its own profile (trips, diagnoses, OBD2 adapter), which can be edited at any time from **Settings → Garage**: name, plate, year, model, and the OBD2 adapter (pair another one or unpair it). To create one, you pick your vehicle **in three lists**: the **brand**,
the **model**, then the **generation and engine**. For example Suzuki › Swift › Sport ZC33S › K14C 1.4 BoosterJet. A search field gets you
there faster ("Clio V 1.0 TCe", "Golf GTI"…).

**Don't know your car's model?** Tap **"I don't know my car's model"** at the top of the list: the OBD2 adapter reads the car's
serial number (VIN) and CarDeck works out, **offline**, the manufacturer and the year (for manufacturers that encode it in the VIN,
which Renault, PSA or Mercedes, for example, don't). It then preselects the brand and lists the models built that year first; when the
model code is known, the vehicle is recognised directly (Swift Sport) or at least its model and generation (Clio V). The VIN doesn't
reliably give the exact model, so you confirm it in the list.
Each launch greets you with a different message.

## Supported vehicles

- **A list of more than 4,200 engines** from 54 brands (Peugeot, Renault, Citroën, Volkswagen, Toyota, Suzuki, BMW, Audi, Porsche,
  Ferrari…) with their models, generations and petrol, diesel, hybrid and LPG engines.
- These vehicles use **standard OBD2 data** (RPM, speed, temperatures, pressures, fault diagnosis, trips and cost). The protocol is
  detected automatically on connection, then remembered for the next ones.
- Your vehicle isn't listed? Pick **Other vehicle**: every petrol car since 2001 and diesel car since 2004 has an OBD2 port.
- Some vehicles are **reverse-engineered** by CarDeck, with model-specific data:

| Model | Reverse-engineered |
|---|---|
| Suzuki Swift Sport ZC33S (K14C 1.4 BoosterJet, 140 hp) | ✅ Read-only (except clearing the codes you ask for), oil temperature, fuel (% and litres), outside temperature, odometer |
| Kia Picanto II (TA) 1.0, 69 hp | 🚧 Reverse engineering in progress: CAN protocol known, 7 modules mapped and queried by the diagnosis (engine, ABS / ESP, power steering identified). Outside temperature, fuel consumption (provisional calibration). Oil temperature, fuel level and odometer not found yet |

The list is a starting point: it hasn't been tested on every car, only on the Swift Sport and the Picanto.

## Languages

CarDeck is available in **English, French, German, Russian and Spanish**. It follows the **phone's language** (English if that
language isn't available). On Android 13 and later, you can also set CarDeck's language on its own: Android settings › Apps › CarDeck ›
Language. Translations live in `app/src/main/assets/i18n/strings.tsv` (one French text per line, followed by each translation).

## OBD2 adapter

CarDeck works with an **ELM327** adapter over **classic Bluetooth**, **Bluetooth LE** or **Wi-Fi**. Plug it into the diagnostic port
(under the steering wheel), switch the ignition on, then pair it with your vehicle from the app.
If the adapter is connected but the car doesn't answer, CarDeck keeps the link and keeps asking: values show up a few seconds after the
ignition is switched on. The very first connection to a car with an unusual protocol can take about 30 seconds.

Can't find the port? **Where is the OBD2 port?** (on the pairing screen, and on the dashboard while no adapter is paired) shows the
socket and a drawing of the cabin with the usual places to look, from the most common (under the steering wheel) to the rarest.

## Respect for your car and your data

- 🔒 On every car, CarDeck is **read-only**: it looks, it writes nothing to the car, apart from clearing fault codes when you ask
  (no coding, no writing, no unlocking).
- 📍 Trips and diagnoses stay **on your phone**. The only things that leave it: the fuel price request (with the trip's arrival
  position, rounded to about 10 km), OpenStreetMap tiles and the update check.
- 🙈 What you share (scan log, Explorer results, trip export) has the **VIN masked**: the first 11 characters (manufacturer,
  model, year, plant) stay readable, the last 6, the serial number that identifies your car, become `******`, in plain text and
  in the raw bytes of the adapter's answers.
- 🔐 Your backups are **encrypted with your own key**, or plain if you want, in a file or on your own SMB server.
- 🔄 Updates are offered at launch (never during a trip) and can be installed from **Settings → App**, where you'll also find the
  changelog. The download shows its progress; the installation waits for the end of the trip, then opens when CarDeck is on screen.

## Install

Download the APK of the latest version from the [releases](https://github.com/ToftMalone/CarDeck/releases) and install it on your
Android phone (8.0 or newer).

📱 **Tablets and car head units**: CarDeck also runs on a tablet and on an Android car head unit (landscape, 1024 × 600 or
800 × 480 screens). Cards keep their size and the screen gets more columns (on wide screens the home cards stay square; the phone in portrait keeps its classic two-column home that fits without scrolling); in landscape, long pages
show two columns so the main actions fit the low height of a car screen.
