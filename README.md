# Hubitat-AlarmDecoder-Pro

**`v1.0.1`** · **Hubitat Elevation** · **Honeywell Vista (ADEMCO) & DSC** · **`~0.06%` C5 Hub Load** · **Apache 2.0**

Modernized, low-overhead Hubitat Elevation app and driver suite for monitoring and controlling **Honeywell Vista (ADEMCO)** and **DSC** alarm panels via the local [AlarmDecoder](https://www.alarmdecoder.com/) webapp and REST/UPnP API (`namespace: kurtsanders`).

> [!TIP]
> **Verified C5 Performance (4d 15h uptime):** `AlarmDecoder UI` used **~2m 30s** (`0.04%` hub time, 97 events, 5.2 KB state) and `AlarmDecoder Pro` used **~1m 45s** (`0.03%` hub time, 0 cloud calls, 7.8 KB state) — roughly **0.06% combined hub load** with zero pending events.

## Architecture Flow

```mermaid
flowchart LR
    Panel["Honeywell Vista / DSC<br/>Alarm Panel"] <-->|"ECP / Keypad Bus"| AD["AlarmDecoder Appliance<br/>(WebApp + REST/UPnP)"]
    AD -->|"UPnP XML Push<br/>(Real-Time)"| UI["AlarmDecoder UI<br/>(Root Driver)"]
    AD <-->|"REST API + asynchttpGet<br/>(/api/v1/zones & send)"| App["AlarmDecoder Pro<br/>(Service Manager App)"]
    UI <-->|"Direct Calls<br/>(No Event Bounce)"| App

    App --> Zones["Zone Child Devices<br/>(Contact / Motion / Shock /<br/>Smoke / CO)"]
    App --> Buttons["Optional Action Switches<br/>(Away / Stay / Night / Disarm)"]
    App --> Notify["Pushover / Twilio Notifications<br/>(Alarm, Fire, Low-Bat & LO BAT)"]
    App <--> HSM["Hubitat Safety Monitor<br/>(Optional Sync)"]
    UI --> Dash["Dashboard Tile<br/>(displayStatus Badge)"]

    classDef hw fill:#1A4B7C,stroke:#0F2E4F,color:#FFFFFF
    classDef core fill:#2C73B8,stroke:#1A4B7C,color:#FFFFFF
    classDef out fill:#28A745,stroke:#1E7E34,color:#FFFFFF
    classDef opt fill:#E67E22,stroke:#BA6115,color:#FFFFFF

    class Panel,AD hw
    class UI,App core
    class Zones,Notify,Dash out
    class Buttons,HSM opt
```

## Key Improvements Over Legacy AlarmDecoder

- **Ultra-low hub load:** Eliminated ~18–20 default panel control/status child devices and replaced synthetic event bouncing with direct parent/driver calls.
- **AlarmDecoder webapp as single source of truth:** **Sync Zones from AlarmDecoder Server** fetches `GET /api/v1/zones?apikey=...`, previews additions/renames/serial updates/driver changes/deletions, lets you pick or override driver types, and supports cancelling with zero changes.
- **Automatic RFX serial extraction:** Parses Honeywell `A###-####`, `###-####`, or bare 7-digit serial numbers from each zone's **Description** field in the AlarmDecoder webapp (keeping **Zone Name** clean for Hubitat labels).
- **Noise-free low-battery alerts:** 24-hour throttled Pushover alerts fire **only** for known/enrolled serials (blocking stray 1-bit RF flip noise) plus Vista keypad `LO BAT <zone>` alerts for all zones.
- **Bidirectional RFX SN auto-learning:** Tracks 4-second `SN ↔ zone` correlations in `state.learnedRfxMap` (mirrored to `AlarmDecoder UI → State Variables`) with strict tie-breaking and a 2-hit threshold before sending a Pushover alert.
- **Dashboard-ready `displayStatus` HTML badge:** Color-coded pill badge emitted only on `panel_state` transitions.
- **Accurate `NIGHT-STAY` detection:** Distinguishes `armed_night` from `armed_stay` using the panel display/flag (`NIGHT`) rather than `perimeter_only`.
- **Opt-in Panel Action Button Switches:** Select only the switch children you actually need for Dashboards, HomeKit, or Rules (`Security Away`, `Security Stay`, `Security Night`, `Security Instant Arm`, `Security Disarm`, `Security Exit`, `Security Chime`, `Security Alarm Bell`, `Security Fire Alarm`, `Security Panic Alarm`, `Security AUX Alarm`). `Security Disarm` matches legacy polarity (`on` when armed).
- **Flexible HSM sync & duplicate-command guard:** Single **HSM Sync Mode** dropdown (`Disabled`, `Two-way (HSM ↔ AlarmDecoder)`, `HSM → AlarmDecoder only`, `AlarmDecoder → HSM only`) plus state-aware arm/disarm checks and a 5-second same-command dedupe so rules firing both HSM and `AlarmDecoder UI` never send redundant commands to the panel.
- **Built-in Intrusion & Fire Alarm notifications:** Optional dedicated `alarmNotificationDevice` (supports Pushover, Twilio SMS, or falls back to `notificationDevice`), `notifyOnAlarm` toggle, and a one-tap **Send Test Alarm Notification** button under **Notifications** on `page_main`.
- **UPnP race dedupe & 2-second zone-name grace delay:** 15-second `atomicState` deduplication prevents duplicate SMS/Pushover alerts (both `ALARMING` and `cleared`) and duplicate status transitions from concurrent UPnP XML frames. Active alarms arriving before faulted zones populate wait 2 seconds so the alert includes the tripped zone name(s).
- **Opt-in armed RFX tracking (`trackRfxWhileArmed`):** Tracks enrolled/confirmed RFX serial numbers while the panel is armed (e.g., bypassed interior motion followers) and automatically resets non-faulted RFX-tripped devices on disarm. When disarmed, zones remain 100% panel-authoritative.
- **Live `page_main` banner & `bypassFaultedZones()`:** App status banner displays `HSM` sync mode alongside `Panel` and `Zones`, plus open/faulted zone names whenever `faultedZoneCount > 0`. `AlarmDecoder UI` adds a `bypassFaultedZones()` command (with 350 ms spacing) for Force Arm Dashboard buttons or Rule Machine.
- **Security & reliability:** Redacts `apikey`, `user_code`, and `keys` to `****` in trace logs, uses `asynchttpGet` for `refresh()`, normalizes empty `panel_bypassed` maps, and auto-disables info/debug/trace logging after 30 minutes.
- **Collision-free hybrid DNIs:** Root `AlarmDecoder UI` keeps raw hex IP (`${state.ip}`) to avoid Hubitat `sys:1` warnings; child devices use `AD-${app.id}-${state.ip}:<suffix>` (`isComponent: false` device-owned tree view).

## `displayStatus` Badge Colors

| `panel_state` | Badge Label | Color | Trigger |
|---|---|---|---|
| `ready` | **Ready** | 🟢 `#28A745` | Panel disarmed and ready |
| `disarmed` | **Disarmed** | 🟢 `#28A745` | Panel disarmed |
| `notready` | **Not Ready** | 🟡 `#F0AD4E` | One or more zones faulted |
| `armed_exit` / `armed_stay_exit` / `armed_night_exit` | **Arming Away / Stay / Night** | 🟠 `#E67E22` | Exit delay active |
| `armed` / `armed_stay` / `armed_night` | **Armed Away / Stay / Night** | 🔴 `#DC3545` | Panel armed |
| `alarming` | **ALARMING** | 🚨 `#B71C1C` | Active intrusion alarm |
| `fire` | **FIRE ALARM** | 🔥 `#D32F2F` | Active fire alarm |

### Dynamic Hubitat Dashboard Tile CSS

To make an entire Hubitat Dashboard tile match the `displayStatus` badge color dynamically (replace `104` with your tile ID):

```css
/* Optional: hide tile title and secondary text */
#tile-104 .tile-title,
#tile-104 .tile-secondary {
  visibility: hidden;
  display: none !important;
}

/* Remove the mismatched inner badge box */
#tile-104 .tile-primary div {
  background-color: transparent !important;
}

/* Match full tile background dynamically to displayStatus */
#tile-104:has(div[style*="#28A745"]) { background-color: #28A745 !important; } /* Ready / Disarmed */
#tile-104:has(div[style*="#F0AD4E"]) { background-color: #F0AD4E !important; } /* Not Ready */
#tile-104:has(div[style*="#E67E22"]) { background-color: #E67E22 !important; } /* Arming */
#tile-104:has(div[style*="#DC3545"]) { background-color: #DC3545 !important; } /* Armed */
#tile-104:has(div[style*="#B71C1C"]) { background-color: #B71C1C !important; } /* ALARMING */
#tile-104:has(div[style*="#D32F2F"]) { background-color: #D32F2F !important; } /* FIRE ALARM */
```

> [!TIP]
> Omit `#tile-104 .tile-title` if you want to keep `AlarmDecoder UI` visible at the bottom of the tile, or omit the `:has(...)` rules and use `background: rgba(128, 128, 128, 0.0) !important;` to float the colored pill on a transparent background.

## AlarmDecoder WebApp Setup (`Settings → Zones`)

**AlarmDecoder Pro** treats the AlarmDecoder webapp database (`/api/v1/zones`) as the single source of truth. Taking a few minutes to standardize entries in the webapp pays off immediately: every Hubitat child device gets the right driver, a clean predictable label, and automatic RFX serial matching.

### Step-by-Step WebApp Configuration

1. Open your AlarmDecoder webapp in a browser and go to **Settings → Zones**.
2. For each active panel zone, enter the **Zone ID** (matching the Vista/DSC zone number, e.g., `9`, `19`, `30`).
3. Format **`Zone Name`** consistently as **`TYPE - Location`** (uppercase type keyword, space-hyphen-space, short readable location):
   - Examples: `DOOR - Kitchen Garage`, `MOTION - Upstairs Hall`, `GLASS - Living Rm`, `FIRE - Upstairs`, `CO - Basement`.
   - **Why this matters:** **Sync Zones** auto-detects the Hubitat driver from the keyword prefix and strips `"- "` to build clean child labels (e.g., `Security Zone 09 - Door Kitchen Garage`).
4. Enter optional metadata in **`Description`** (this field is **never** appended to Hubitat device labels):
   - **RFX Serial Number** (required for noise-free enrolled low-battery alerts and opt-in `trackRfxWhileArmed`). Supported formats:
     - `A###-####` (e.g., `A097-3673` → parsed as `0973673`)
     - `###-####` (e.g., `007-2436` → parsed as `0072436`)
     - `#######` (any bare 7-digit number, e.g., `0582769`)
   - **Optional Loop Reference** (`L1`–`L4` or `Loop 1`–`Loop 4`): add a space after the serial number (e.g., `A097-3673 L2`) for your own documentation/troubleshooting.
   - Example combined `Description`: `A097-3673 L1` or `0582769 L2 (rear door)`.
5. Click **Save** on each zone entry in the webapp.
6. In Hubitat, open **AlarmDecoder Pro** → **Sync Zones from AlarmDecoder Server** to preview and apply changes.

### Recommended `Zone Name` Format

| Prefix / Keyword | Auto-Detected Driver | WebApp `Zone Name` Example | Hubitat Child Label |
|---|---|---|---|
| `DOOR` / `WINDOW` / `GATE` / `GARAGE` / `PATIO` / `SAFE` | Contact Sensor | `DOOR - Kitchen Garage` | `Security Zone 09 - Door Kitchen Garage` |
| `MOTION` / `PIR` | Motion Detector | `MOTION - Upstairs Hall` | `Security Zone 30 - Motion Upstairs Hall` |
| `GLASS` / `SHOCK` / `BREAK` | Shock / Glass Sensor | `GLASS - Living Rm` | `Security Zone 11 - Glass Living Rm` |
| `FIRE` / `SMOKE` | Smoke / Fire Alarm | `FIRE - Upstairs` | `Security Zone 13 - Fire Upstairs` |
| `CO` / `CARBON` | Carbon Monoxide Detector | `CO - Basement` | `Security Zone 15 - Co Basement` |

> [!TIP]
> Other contact keywords recognized automatically include `ENTRY`, `CONTACT`, `CABINET`, and `HATCH`. Zones without a matching keyword still sync cleanly — **Sync Zones** flags them with `⚠` so you can pick the driver type from the dropdown.

| WebApp Field | Purpose | Example |
|---|---|---|
| **Zone Name** | `TYPE - Location` name for auto-typing and Hubitat labels | `DOOR - Kitchen Garage` |
| **Description** | Optional RFX serial number (and optional loop note for reference) | `A097-3673` or `A097-3673 L2` |

> [!NOTE]
> Adding a serial number to a zone's **Description** without a `zoneLoop` keeps that zone in **both** `zoneDeviceMap` (panel-authoritative open/closed tracking when disarmed) and `serialDeviceMap` (exact low-battery SN matching and optional `trackRfxWhileArmed` tracking). **Loop values** (e.g., `L1`–`L4`) can be noted in **Description** for reference; **Sync Zones** intentionally leaves `zoneLoop` unset to avoid false negatives when disarmed.

### Optional: Finding Wireless RFX Serial Numbers & Loop Numbers on a Honeywell Vista Panel (`*56`)

If you want to record exact RFX serial numbers and loop numbers for your wireless zones (for example, to populate the webapp **Description** field), you can read them directly from a Honeywell Vista 15P/20P alpha keypad without changing any panel programming:

1. Confirm the panel is **disarmed** and shows **Ready**.
2. Enter installer programming mode: **`[INSTALLER CODE] + 8 + 0 + 0`** (the keypad displays `20`).
3. Enter zone programming: **`*56`**. When prompted `Set to Confirm? 0=No, 1=Yes`, press **`0`** then **`*`**.
4. At **`Enter Zn Num.`**, type the 2-digit zone number (e.g., `09`) and press **`*`**.
5. Press **`*`** repeatedly to step through the read-only summary screens (`ZT`, `P`, `RC`, `HW`, `RT`) **without changing any digits** until you reach **`Input S/N: L`**.
6. Write down the **7-digit serial number** (shown as `A###-####`) and the **Loop number** (`1`–`4`, shown under `L`).
7. Press **`*`** to step back out to **`Enter Zn Num.`**, then repeat steps 4–6 for your next wireless zone.
8. When finished, type **`00`** + **`*`** at **`Enter Zn Num.`** to exit `*56`.
9. **Exit programming mode with `*99`.**

> [!WARNING]
> Always exit Honeywell Vista programming mode with **`*99`**. **Do not** press **`*98`**, which disables installer-code re-entry from the keypad.

> [!TIP]
> **Prefer not to touch `*56`?** Leave **Description** blank at first and enable **Debug Logging** temporarily (or watch `AlarmDecoder UI → State Variables → learnedRfxMap`). **AlarmDecoder Pro** automatically correlates RFX trips with panel zone faults within a 4-second window and records candidate serial numbers for you.

## Installation

1. **Recommended (HPM):** Install **AlarmDecoder Pro** via **Hubitat Package Manager** (`KurtSanders/HubitatPackages`, category **Safety & Security**).
   - **Manual alternative:** Import **`bundles/AlarmDecoderPro.zip`** in Hubitat (**Bundles → Import ZIP**).
2. Add the **AlarmDecoder Pro** user app, discover/select your AlarmDecoder appliance, enter your **API Key** and **Alarm Code**, choose your **Panel Type** (`ADEMCO` or `DSC`), and click **Next**.
3. Run **Sync Zones from AlarmDecoder Server**, review the preview, and tap **Apply Changes**.
4. Configure optional **Panel Action Button Switches**, **Room Assignment**, **Notifications** (including **Send Test Alarm Notification**), **HSM Sync Mode**, and click **Done**.

## Migrating Side-by-Side from Legacy AlarmDecoder (with Soak Period)

Because **AlarmDecoder Pro** uses parent-owned children and collision-free hybrid DNIs, you can run it **side-by-side** with the legacy AlarmDecoder app during a soak period before cutting over your rules.

> [!IMPORTANT]
> Hubitat's **Swap Device** tool excludes child devices. Use each legacy device's **In Use By** list to move rules, apps, and dashboards over to the new `AlarmDecoder Pro` children.

### Phase 1 — Install Side-by-Side

1. Disable **HSM integration** on the **legacy** AlarmDecoder app (if enabled).
2. Rename **only** the legacy root `AlarmDecoder UI` **Device Network ID (DNI)** (for example, `0A000026` → `OLD-0A000026`). Legacy child DNIs do not need to be changed.
3. Install **AlarmDecoder Pro** using the [Installation](#installation) steps above, leaving **HSM Sync Mode** set to **`Disabled`** during your initial soak test.

### Phase 2 — Recommended Soak Period (3–7 Days)

Run both integrations in parallel for several days with normal household activity and verify:

- **Zone parity:** Spot-check doors, windows, and motion sensors to confirm faults and restores match 1:1 between legacy and Pro child devices.
- **`displayStatus` accuracy:** Verify `AlarmDecoder UI` transitions cleanly across `Ready`, `Not Ready`, `Arming`, `Armed`, and `NIGHT-STAY`.
- **Notifications:** Click **Send Test Alarm Notification** on `page_main` to verify Pushover/Twilio delivery, and confirm enrolled low-battery alerts don't fire false positives.
- **RFX armed tracking (if enabled):** If using `trackRfxWhileArmed`, confirm bypassed interior sensors update while armed and reset cleanly on disarm.
- **Hub load & logs:** Check **Logs → App Stats / Device Stats** and confirm low CPU/DB usage and zero recurring errors.

### Phase 3 — Migrate Rules, Dashboards & HSM

1. Open each **legacy** device and check its **In Use By** section (start with low-risk notification rules or dashboards before arming/disarming rules).
2. Swap each rule, button controller, HomeKit bridge entry, or Dashboard tile to the matching **AlarmDecoder Pro** child device (or optional `Security *` switch).
3. Update your Hubitat Dashboard CSS to target the new Pro `AlarmDecoder UI` tile ID (see [Dynamic Hubitat Dashboard Tile CSS](#dynamic-hubitat-dashboard-tile-css)).
4. Once all arm/disarm rules point to **AlarmDecoder Pro**, re-enable your preferred **HSM Sync Mode** (`Two-way`, `HSM → Panel`, or `Panel → HSM`) under **Update Service Settings**.
5. Run a quick live arm/disarm test (and remember: on Honeywell Vista panels, wait 5 seconds and send **Disarm** a second time after an alarm to clear alarm memory back to `Ready`).

### Phase 4 — Decommission Legacy AlarmDecoder

1. Confirm every legacy device shows an empty **In Use By** section.
2. Remove the **legacy** AlarmDecoder app (and any orphaned legacy devices, if present).
3. Keep `AlarmDecoder Pro` logging off after testing (enabled logs also auto-disable after 30 minutes).

## Repository Layout

| Path | Description |
|---|---|
| `apps/AlarmDecoderProService.groovy` | **AlarmDecoder Pro** service manager app |
| `devices/AlarmDecoderProNetworkAppliance.groovy` | Root **AlarmDecoder UI** appliance driver |
| `devices/AlarmDecoderPro*.groovy` | Virtual sensor and action button child drivers |
| `tools/build_bundle.py` | Builds the Hubitat ZIP bundle (Optional) |
| `bundles/AlarmDecoderPro.zip` | Ready-to-import Hubitat bundle |
| `HUBITAT_FORUM_ANNOUNCEMENT.md` | Release announcement draft for Hubitat Community |
| `packageManifest.json` | Hubitat Package Manager (HPM) manifest |
