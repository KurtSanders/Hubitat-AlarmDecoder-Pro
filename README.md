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
    App --> Notify["Pushover Notifications<br/>(Enrolled Low-Bat & LO BAT)"]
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

1. Open your AlarmDecoder webapp and go to **Settings → Zones**.
2. Set **`Zone Name`** using a **`TYPE - Location`** format (for example, `DOOR - Kitchen Garage`, `MOTION - Upstairs Hall`, `GLASS - Living Rm`, `FIRE - Upstairs`). **AlarmDecoder Pro** auto-detects the Hubitat driver type from the keyword prefix and uses the name to build the child device label (stripping `"- "` when formatting).
3. Put optional metadata in **`Description`** (never shown in Hubitat device labels). For RFX serial numbers, use any supported format:
   - `A###-####` (e.g., `A097-3673` → `0973673`)
   - `###-####` (e.g., `007-2436` → `0072436`)
   - `#######` (any 7-digit number, e.g., `0582769`)
4. Click **Save** in the webapp, then run **Sync Zones from AlarmDecoder Server** in **AlarmDecoder Pro**.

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

| Field | Purpose | Example |
|---|---|---|
| **Zone Name** | `TYPE - Location` name for auto-typing and Hubitat labels | `DOOR - Kitchen Garage` |
| **Description** | Optional RFX serial number (and optional loop note for reference) | `A097-3673` or `A097-3673 L2` |

> [!NOTE]
> Adding a serial number to a zone's **Description** without a `zoneLoop` keeps that zone in **both** `zoneDeviceMap` (open/closed fault tracking) and `serialDeviceMap` (exact low-battery SN matching). **Loop values** (e.g., `L1`–`L4` / `Loop 1`–`Loop 4`) can be noted in **Description** for reference, though **Sync Zones** does not auto-parse `zoneLoop` yet.

## Installation

1. Import **`bundles/AlarmDecoderPro.zip`** in Hubitat (**Bundles → Import ZIP**).
2. Add the **AlarmDecoder Pro** user app, discover/select your AlarmDecoder appliance, and click **Done**.
3. Open **AlarmDecoder UI**, enter your **API Key** and **Alarm Code**, save preferences, and click **Refresh**.
4. Reopen **AlarmDecoder Pro**, run **Sync Zones from AlarmDecoder Server**, select any optional **Panel Action Button Switches** and notification device, and click **Done**.

## Migrating Side-by-Side from Legacy AlarmDecoder

> [!IMPORTANT]
> Hubitat's **Swap Device** tool excludes child devices. Use each legacy device's **In Use By** list to move rules and dashboards over to the new `AlarmDecoder Pro` children.

1. Disable **HSM integration** on the legacy app (if enabled).
2. Rename **only** the legacy root `AlarmDecoder UI` DNI (e.g., `0A000026` → `OLD-0A000026`). Legacy child DNIs do not need to be changed.
3. Install `bundles/AlarmDecoderPro.zip` and complete steps 2–4 above (leaving HSM **off**).
4. Swap references using each legacy device's **In Use By** list.
5. Verify arm/disarm and zone faults, then enable HSM integration on **AlarmDecoder Pro** and remove the legacy app.

> [!WARNING]
> If viewing zone serials and loops from a Honeywell Vista 20P keypad via `*56`, always exit programming mode with **`*99`** (avoid **`*98`**, which disables installer-code re-entry).

## Building the Bundle

```bash
python3 build_bundle.py
```

Outputs `bundles/AlarmDecoderPro.zip`.

## Repository Layout

| Path | Description |
|---|---|
| `apps/AlarmDecoderProService.groovy` | **AlarmDecoder Pro** service manager app |
| `devices/AlarmDecoderProNetworkAppliance.groovy` | Root **AlarmDecoder UI** appliance driver |
| `devices/AlarmDecoderPro*.groovy` | Virtual sensor and action button child drivers |
| `build_bundle.py` | Builds the Hubitat ZIP bundle |
| `bundles/AlarmDecoderPro.zip` | Ready-to-import Hubitat bundle |
