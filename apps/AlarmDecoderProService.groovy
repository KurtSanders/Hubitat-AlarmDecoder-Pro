/**
 *  AlarmDecoder Service Manager
 *
 *  Copyright 2016-2019 Nu Tech Software Solutions, Inc.
 *  Copyright 2026 Kurt Sanders (Hubitat performance & optimization refactor)
 *
 *  Licensed under the Apache License, Version 2.0 (the "License"); you may not
 *  use this file except in compliance with the License. You may obtain a copy
 *  of the License at:
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 *  WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 *  License for the specific language governing permissions and limitations
 *  under the License.
 *
 *  v1.0.1 - 2026-12-31 - Kurt Sanders
 *    - Replaced legacy HSM booleans with single hsmSyncMode dropdown
 *      (Disabled, Two-way, HSM -> AlarmDecoder, AlarmDecoder -> HSM),
 *      preserving backwards compatibility with existing boolean settings.
 *
 *  v1.0.0 - 2026-12-30 - Kurt Sanders
 *    - Initial release of AlarmDecoder Pro (namespace: kurtsanders).
 *    - AlarmDecoder webapp (/api/v1/zones) sync with automatic RFX serial
 *      extraction from Description, opt-in panel action button switches,
 *      bidirectional RFX SN auto-learning, and 24h-throttled low-battery alerts.
 *    - Direct parent/driver calls replacing synthetic event bounce; 30-minute
 *      auto-off logging; hybrid DNI scheme with device-owned children.
 */

import groovy.transform.Field

@Field static final String APPNAMESPACE = "kurtsanders"
@Field static final String VERSION = "1.0.1"
@Field static final String SSDPTERM = "urn:schemas-upnp-org:device:AlarmDecoder:1"
@Field static final boolean NOCREATEDEV = false
@Field static final long LOW_BAT_NOTIFY_COOLDOWN_MS = 86400000L // 24 hours
@Field static final long RFX_CORRELATION_WINDOW_MS = 4000L // 4 seconds for SN <-> zone auto-learning
@Field static final int RFX_LEARN_MIN_HITS = 2 // Require 2+ consistent correlations before notifying
@Field static final long ALARM_NOTIFY_DEDUPE_MS = 15000L // 15s dedupe for concurrent UPnP alarm frames
@Field static final long STATUS_DEDUPE_MS = 15000L // 15s dedupe for concurrent UPnP arm/disarm status frames

@Field static final Map HSM_SYNC_OPTIONS = [
  "off"          : "Disabled",
  "bidirectional": "Two-way (HSM ↔ AlarmDecoder)",
  "hsmToPanel"   : "HSM → AlarmDecoder only",
  "panelToHsm"   : "AlarmDecoder → HSM only"
]

@Field static final String lname = "AlarmDecoder"
@Field static final String sname = "Security"
@Field static final String guiname = "AlarmDecoder UI"

@Field static final Map PANEL_ACTION_BUTTONS = [
  "alarmBell"  : "Security Alarm Bell",
  "alarmAUX"   : "Security AUX Alarm",
  "armAway"    : "Security Away",
  "chimeMode"  : "Security Chime",
  "disarm"     : "Security Disarm",
  "exit"       : "Security Exit",
  "alarmFire"  : "Security Fire Alarm",
  "armInstant" : "Security Instant Arm",
  "armNight"   : "Security Night",
  "alarmPanic" : "Security Panic Alarm",
  "armStay"    : "Security Stay"
]

@Field static final Map ZONE_DRIVER_MAP = [
  "contact": "AlarmDecoder virtual contact sensor",
  "smoke"  : "AlarmDecoder virtual smoke alarm",
  "co"     : "AlarmDecoder virtual carbon monoxide detector",
  "shock"  : "AlarmDecoder virtual shock sensor",
  "motion" : "AlarmDecoder virtual motion detector"
]

@Field static final Map DEFAULT_CURRENT_STATES = [
  "AlarmDecoder network appliance"              : "displayStatus",
  "AlarmDecoder virtual contact sensor"         : "contact",
  "AlarmDecoder virtual motion detector"        : "motion",
  "AlarmDecoder virtual shock sensor"           : "shock",
  "AlarmDecoder virtual smoke alarm"            : "smoke",
  "AlarmDecoder virtual carbon monoxide detector": "carbonMonoxide",
  "AlarmDecoder action button indicator"        : "switch"
]

@Field static final Map cid_numbers = [
  "0"       : "000 - Other / Custom",
  "10?"     : "100-102 - ALL Medical alarms",
  "11?"     : "110-118 - ALL Fire alarms",
  "12?"     : "120-126 - ALL Panic alarms",
  "13?"     : "130-139 - ALL Burglar alarms",
  "14?"     : "140-149 - ALL General alarms",
  "1[5-6]?" : "150-169 - ALL 24 HOUR AUX alarms",
  "154"     : "154 - Water Leakage",
  "158"     : "158 - High Temp",
  "162"     : "162 - Carbon Monoxide Detected",
  "301"     : "301 - AC Loss",
  "3??"     : "3?? - All System Troubles",
  "401"     : "401 - Arm AWAY OPEN/CLOSE",
  "441"     : "441 - Arm STAY OPEN/CLOSE",
  "4[0,4]1" : "4[0,4]1 - Arm Stay or Away OPEN/CLOSE"
]

def getHubAction(action, method = null) {
  if (!method) method = hubitat.device.Protocol.LAN
  return new hubitat.device.HubAction(action, method)
}

definition(
  name: "AlarmDecoder Pro",
  namespace: "kurtsanders",
  author: "Kurt Sanders",
  description: "AlarmDecoder Pro - Hubitat Optimized v${VERSION}",
  category: "My Apps",
  singleInstance: true
) {}

preferences {
  page(name: "page_main", install: false, uninstall: true)
  page(name: "page_discover", content: "page_discover", install: false, uninstall: false)
  page(name: "page_setup_zones", content: "page_setup_zones", install: true, uninstall: false)
  page(name: "page_sync_zones", content: "page_sync_zones", install: false, uninstall: false)
  page(name: "page_sync_zones_apply", content: "page_sync_zones_apply", install: true, uninstall: false)
  page(name: "page_cid_management", content: "page_cid_management", install: false, uninstall: false)
  page(name: "page_add_new_cid", content: "page_add_new_cid", install: false, uninstall: false)
  page(name: "page_add_new_cid_confirm", content: "page_add_new_cid_confirm", install: false, uninstall: false)
  page(name: "page_remove_selected_cid", content: "page_remove_selected_cid", install: false, uninstall: false)
  page(name: "page_rfx_management", content: "page_rfx_management", install: false, uninstall: false, refreshInterval: 5)
  page(name: "page_add_new_rfx", content: "page_add_new_rfx", install: false, uninstall: false)
  page(name: "page_add_new_rfx_confirm", content: "page_add_new_rfx_confirm", install: false, uninstall: false)
  page(name: "page_remove_selected_rfx", content: "page_remove_selected_rfx", install: false, uninstall: false)
  page(name: "page_relink_update", content: "page_relink_update", install: false, uninstall: false)
  page(name: "page_select_device", content: "page_select_device", install: false, uninstall: false, refreshInterval: 5)
}

def getText(String name, Object... args) {
  def en_strings = [
    "home": "home",
    "home_screen": "Press the < arrow above two times to return home.",
    "no_save_note": "Do not use the \"Save\" button on this page.",
    "save_note": "Press \"Save\" buttons on this page to install the service devices.",
    "done_note": "Press \"Done\" button on this page to install the service devices.",
    "input_selected_devices_title": "Select device (%s found).",
    "section_monitor_integration": "Monitor integration",
    "section_zone_sensor_settings": "Zone Sensors",
    "section_mon_integration": "Monitor Integration",
    "tap_here": "[ * TAP HERE * ]",
    "press_back_note": "Press the < arrow above to return to the previous page.",

    "page_main_title": "Setup And Management (v${VERSION})",
    "page_main_device_found": "${lname} service found.\nSelect from management options below.",
    "info_logging": "Enable Info logging",
    "debug_logging": "Enable debug logging",
    "trace_logging": "Enable trace logging",

    "page_discover_title": "Install Service",
    "page_discover_desc": "Tap to discover and install your ${lname} Appliance.",
    "page_discover_section_selected_device": "Selected device info: %s",
    "section_zone_provisioning": "Zone Provisioning",

    "hsmSyncModeTitle": "Hubitat Safety Monitor (HSM) Sync Mode",
    "defaultSensorToClosed": "Default zone sensors to closed?",

    "page_cid_management_title": "Contact ID Device Management",
    "page_cid_management_desc": "Tap to manage virtual devices.",
    "input_cid_devices_title": "Remove installed CID virtual devices.",
    "input_cid_devices_desc": "Tap to select.",
    "page_add_new_cid_title": "Add New Contact ID Virtual Switch",
    "page_add_new_cid_desc": "Tap to add new CID switch",
    "section_build_cid": "CODE mask: %s",
    "input_cid_number_title": "Select the CID number for this device",
    "input_cid_number_desc": "Tap to select",
    "input_cid_number_raw_title": "Enter raw Contact ID CODE or simple regex pattern",
    "section_cid_value": "USER# or ZONE# mask : %s",
    "input_cid_value_title": "Zero padded 3 digit User# or Zone# or simple regex pattern ex. '001' or '???'",
    "section_cid_partition": "Partition mask: %s",
    "input_cid_partition_title": "Enter the partition. Use 0 for system and ? for any.",
    "section_cid_name": "Device Name",
    "input_cid_name_title": "Enter the new device name or blank for auto",
    "section_cid_label": "Device Label",
    "input_cid_label_title": "Enter the new device label or blank for auto",
    "page_add_new_cid_confirm_title": "Add new CID switch : %s",
    "add_new_cid_confirm_info": "Attempted to add new CID device. This may fail if the device is in use. If it fails review the log. Press back to continue.",
    "href_add_new_cid_confirm_desc": "Tap to confirm and add",
    "page_remove_selected_cid_title": "Remove selected virtual CID devices",
    "page_remove_selected_cid_desc": "Tap to remove selected virtual CID device",
    "page_remove_selected_cid_info": "Attempted to remove selected devices. If it fails review the log. Press back to continue.",

    "page_rfx_management_title": "RFX Device Management",
    "page_rfx_management_desc": "Tap to manage virtual devices.",
    "input_rfx_devices_title": "Selected RFX devices to remove.",
    "input_rfx_devices_desc": "Tap to select.",
    "page_remove_selected_rfx_title": "Remove selected RFX devices.",
    "page_add_new_rfx_title": "Add New RFX Virtual Device",
    "page_add_new_rfx_desc": "To add new RFX virtual device\n%s",
    "page_add_new_rfx_confirm": "Tap to confirm and add.",
    "page_remove_selected_rfx": "Remove Selected Virtual Device.",
    "section_build_rfx": "Build Device Name :",
    "input_rfx_name": "Enter the new device name or blank for auto.",
    "input_rfx_label": "Enter the new device label or blank for auto.",
    "input_rfx_sn": "Enter Serial # or simple REGEX pattern.",
    "input_rfx_supv": "Supervision bit: Enter 1 to watch or ? to ignore.",
    "input_rfx_bat": "Battery: Enter 1 to monitor or ? to ignore.",
    "input_rfx_loop0": "Loop 0: Enter 1 to monitor or ? to ignore.",
    "input_rfx_loop1": "Loop 1: Enter 1 to monitor or ? to ignore.",
    "input_rfx_loop2": "Loop 2: Enter 1 to monitor or ? to ignore.",
    "input_rfx_loop3": "Loop 3: Enter 1 to monitor or ? to ignore.",

    "page_select_device_title": "Select ${lname} Appliance",
    "page_select_device_desc": "To select the local ${lname} Appliance this service will connect to. Be sure the WEBAPP UPNP notification service is enabled.",

    "info_confirm_relink_update": "To update the ${lname} service to link to the selected device at (%s).",
    "page_relink_update_title": "Update Service Settings",
    "page_relink_update_desc": "Configure HSM Synchronization, default sensor state, or re-link the ${lname} Appliance if the IP or MAC address changes.\nTap to select.",
    "page_relink_section_active_device": "Linked device info: %s",
    "page_relink_section_selected_device": "Selected device info: %s",
    "info_relink_update_done": "Attempted to re-link the selected devices. If it fails review the log.",

    "": ""
  ]
  if (args) {
    try {
      return String.format(en_strings[name], args)
    } catch (Exception ex) {
      log.error "***SZT***:${name}"
      return "**SZT***:err:${name}"
    }
  }
  return en_strings[name]
}

mappings {
  path("/update") {
    action: [GET: "webserviceUpdate"]
  }
}

/*** Pages/UI ***/

def section_save_note() {
  section(getText("done_note")) {}
}

def section_no_save_note() {
  // Intentionally empty so Hubitat's native Back button remains visible
}

def section_home() {
  section(getText("home")) {
    href(
      name: "href_home",
      title: getText("tap_here"),
      required: false,
      description: getText("home_screen"),
      page: "page_main"
    )
  }
}

private String bannerHtml(String subtitle = "") {
  def sub = subtitle ? "<div style='font-size:12px;opacity:0.9;margin-top:2px;'>${subtitle}</div>" : ""
  return "<div style='background:linear-gradient(90deg,#1A4B7C,#2C73B8);color:#fff;padding:10px 14px;border-radius:6px;margin-bottom:8px;'>" +
         "<div style='font-size:16px;font-weight:bold;'>AlarmDecoder Pro <span style='font-size:12px;font-weight:normal;opacity:0.85;'>v${VERSION}</span></div>" +
         sub + "</div>"
}

private String secTitle(String title) {
  return "<span style='color:#1A4B7C;font-weight:bold;'>${title}</span>"
}

def page_main() {
  state.syncZonesNeedsFetch = true
  state.syncReturnPage = "page_main"
  def children = getChildDevices()
  if (!children) {
    initSubscriptions()
    discover_alarmdecoder()
  }

  def primary = children ? getChildDevice(getDeviceKey()) : null
  def panelState = primary?.currentValue("panel_state") ?: "unknown"
  def faultCount = primary?.currentValue("faultedZoneCount") ?: 0
  def zoneCount = state.zoneDeviceMap?.size() ?: 0
  def stateColor = (panelState in ["alarming", "fire"]) ? "#D9534F" : (panelState?.startsWith("armed") ? "#F0AD4E" : "#5CB85C")
  def hsmModeMap = ["bidirectional": "Two-way", "hsmToPanel": "HSM → Panel", "panelToHsm": "Panel → HSM", "off": "Off"]
  def hsmModeLabel = hsmModeMap[getHsmSyncMode()] ?: "Off"
  String faultedBannerLine = ""
  if (faultCount > 0) {
    def faultList = primary?.getStateValue("faulted_zones") ?: []
    def faultNames = faultList.collect { z ->
      def zKey = normalizeZoneKey(z)
      def padded = zKey.padLeft(2, "0")
      def entries = state.zoneDeviceMap?.get(zKey)
      def labels = entries?.collect { getManagedChildDevice(it.dni)?.displayName }?.findAll { it }
      labels ? labels.join(", ") : "Zone ${padded}"
    }.findAll { it }.unique()
    if (faultNames) {
      faultedBannerLine = "<div style='font-size:11px;margin-top:3px;opacity:0.95;'>Open / Faulted: <b>${faultNames.join('; ')}</b></div>"
    }
  }

  dynamicPage(name: "page_main", install: (children ? true : false), uninstall: true, title: getText("page_main_title")) {
    if (!children) {
      section("") {
        paragraph bannerHtml("Initial Setup — discover and connect to your AlarmDecoder appliance")
        href(
          name: "href_discover",
          title: getText("page_discover_title"),
          required: false,
          description: getText("page_discover_desc"),
          page: "page_discover"
        )
      }
    } else {
      section("") {
        paragraph bannerHtml(
          "Connected: <b>${state.urn ?: getDeviceKey()}</b> &nbsp;|&nbsp; " +
          "Panel: <span style='background:${stateColor};color:#fff;padding:1px 6px;border-radius:4px;font-weight:bold;'>${panelState}</span> &nbsp;|&nbsp; " +
          "HSM: <b>${hsmModeLabel}</b> &nbsp;|&nbsp; " +
          "Zones: <b>${zoneCount}</b> (Faulted: <b>${faultCount}</b>)" +
          faultedBannerLine
        )
      }
      section(secTitle("Management")) {
        href(
          name: "href_cid_management",
          title: getText("page_cid_management_title"),
          required: false,
          description: getText("page_cid_management_desc"),
          page: "page_cid_management"
        )
        href(
          name: "href_rfx_management",
          title: getText("page_rfx_management_title"),
          required: false,
          description: getText("page_rfx_management_desc"),
          page: "page_rfx_management"
        )
        href(
          name: "href_relink_update",
          title: getText("page_relink_update_title"),
          required: false,
          description: getText("page_relink_update_desc"),
          page: "page_relink_update"
        )
      }
      section(secTitle(getText("section_zone_provisioning"))) {
        href(
          name: "href_sync_zones",
          title: "Sync Zones from AlarmDecoder Server",
          required: false,
          description: "Fetch zones from the webapp (/api/v1/zones), verify device types, and apply any add/update/delete changes.",
          page: "page_sync_zones"
        )
        paragraph "<div style='background:#EEF5FC;border-left:4px solid #2C73B8;padding:6px 10px;border-radius:3px;font-size:12px;'><b>Source of truth:</b> Define and maintain all zones in the AlarmDecoder webapp (<b>Settings → Zones</b>), then run <b>Sync Zones from AlarmDecoder Server</b> above to mirror them in Hubitat.</div>"
        def enrolledSnCount = state.serialDeviceMap?.size() ?: 0
        input(
          name: "trackRfxWhileArmed",
          type: "bool",
          title: "Track enrolled RFX sensors while panel is armed (e.g., bypassed interior motions)",
          defaultValue: false,
          submitOnChange: true
        )
        if (settings?.trackRfxWhileArmed && enrolledSnCount == 0) {
          paragraph "<div style='background:#FFF8E6;border-left:4px solid #F0AD4E;padding:6px 10px;border-radius:3px;font-size:12px;'><b>No confirmed RFX serial numbers enrolled yet.</b> Add sensor serial numbers to each wireless zone's <b>Description</b> in the AlarmDecoder webapp and run <b>Sync Zones</b> above before relying on this feature.</div>"
        } else if (settings?.trackRfxWhileArmed) {
          paragraph "<div style='background:#EEF5FC;border-left:4px solid #2C73B8;padding:6px 10px;border-radius:3px;font-size:12px;'>Active for <b>${enrolledSnCount}</b> confirmed RFX serial number(s) while armed. When disarmed, zones remain 100% panel-authoritative.</div>"
        }
      }
      section(secTitle("Device Display & Room Assignment")) {
        def roomOptions = fetchHubRooms()
        input(
          name: "deviceRoomId",
          type: "enum",
          title: "Assign all AlarmDecoder Pro devices to Room (Optional)",
          options: roomOptions,
          required: false
        )
        paragraph "<span style='font-size:12px;color:#555;'>Automatically sets each device's <b>Default Current State</b> (<code>displayStatus</code>, <code>contact</code>, <code>motion</code>, <code>shock</code>, <code>smoke</code>, <code>carbonMonoxide</code>, <code>switch</code>) and assigns the selected Room when you click <b>Done</b> or sync zones. <i>(Requires Hub Login Security off.)</i></span>"
      }
      section(secTitle("Panel Action Button Switches (Optional)")) {
        input(
          name: "panelActionButtons",
          type: "enum",
          title: "Optional switch children to create for Dashboards, HomeKit, or Rules",
          options: PANEL_ACTION_BUTTONS,
          multiple: true,
          required: false
        )
        paragraph "<span style='font-size:12px;color:#555;'>Leave blank to keep everything on <b>AlarmDecoder UI</b> only. Unselecting a button deletes its child switch when you click <b>Done</b>.</span>"
      }
      section(secTitle("Pet Safety ArmAway Override")) {
        input "petSafetySwitch", "capability.switch",
          title: "Optional: Designate a switch when ON will override armAway to armStay state.",
          multiple: false
      }
      section(secTitle("Notifications")) {
        input name: "notificationDevice", type: "capability.notification", title: "Send Error & Low Battery Notifications (e.g. Pushover)", multiple: true
        input name: "notifyLowBattery", type: "bool", title: "Notify on RFX low battery (once per 24h per sensor)", defaultValue: true
        input name: "alarmNotificationDevice", type: "capability.notification", title: "Send Intrusion & Fire Alarm Notifications (e.g. Pushover / Twilio — optional; defaults to above if blank)", multiple: true, required: false
        input name: "notifyOnAlarm", type: "bool", title: "Notify when panel enters or clears Alarm / Fire state", defaultValue: true
        input name: "TestAlarmNotification", type: "button", title: "Send Test Alarm Notification"
        if (state.lastTestAlarmStatus) {
          paragraph "<span style='font-size:12px;color:#555;'>${state.lastTestAlarmStatus}</span>"
        }
      }
      section(secTitle("Log Options")) {
        paragraph "<span style='font-size:12px;color:#555;'>Enabled logging options automatically turn off after <b>30 minutes</b>.</span>"
        input("infoOutput", "bool", title: getText("info_logging"), submitOnChange: true)
        input("debugOutput", "bool", title: getText("debug_logging"), submitOnChange: true)
        input("traceOutput", "bool", title: getText("trace_logging"), submitOnChange: true)
      }
    }
  }
}

boolean checkPetSafetySwitch() {
  return (petSafetySwitch?.currentSwitch == 'on')
}

def appButtonHandler(String buttonName) {
  if (buttonName == "RefetchSyncZones") {
    state.syncZonesNeedsFetch = true
  } else if (buttonName == "TestAlarmNotification") {
    def targets = settings?.alarmNotificationDevice ?: settings?.notificationDevice
    String ts = new Date().format("HH:mm:ss", location?.timeZone ?: TimeZone.getDefault())
    if (!targets) {
      log.warn "AlarmDecoder: Test alarm notification skipped — no notification device configured."
      state.lastTestAlarmStatus = "Last test (${ts}): No notification device selected."
      return
    }
    String msg = "AlarmDecoder TEST: Alarm notification test from AlarmDecoder Pro (v${VERSION})."
    log.info msg
    targets.each { dev -> dev.deviceNotification(msg) }
    def names = targets.collect { it.displayName }.join(", ")
    state.lastTestAlarmStatus = "Last test sent at ${ts} to: <b>${names}</b>"
  }
}

def infoOff() {
  app.updateSetting("infoOutput", [value: "false", type: "bool"])
  log.warn "AlarmDecoder: Info logging disabled."
}

def debugOff() {
  app.updateSetting("debugOutput", [value: "false", type: "bool"])
  log.warn "AlarmDecoder: Debug logging disabled."
}

def traceOff() {
  app.updateSetting("traceOutput", [value: "false", type: "bool"])
  log.warn "AlarmDecoder: Trace logging disabled."
}

def page_cid_management() {
  return dynamicPage(name: "page_cid_management", title: getText("page_cid_management_title")) {
    def found_devices = []
    getManagedChildDevices().each { device ->
      if (device.deviceNetworkId.contains(":CID-")) {
        found_devices << getDeviceNamePart(device)
      }
    }
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Contact ID (CID) Virtual Switches &nbsp;|&nbsp; Installed: <b>${found_devices.size()}</b>")
    }
    section(secTitle("Manage CID Devices")) {
      if (found_devices.size()) {
        input(
          name: "input_cid_devices",
          type: "enum",
          required: false,
          multiple: true,
          options: found_devices,
          title: getText("input_cid_devices_title"),
          description: getText("input_cid_devices_desc"),
          submitOnChange: true
        )
        if (input_cid_devices) {
          href(
            name: "href_remove_selected_cid",
            required: false,
            page: "page_remove_selected_cid",
            title: getText("page_remove_selected_cid_title"),
            description: getText("page_remove_selected_cid_desc")
          )
        }
      }
    }
    section {
      href(
        name: "href_add_new_cid",
        required: false,
        page: "page_add_new_cid",
        title: getText("page_add_new_cid_title"),
        description: getText("page_add_new_cid_desc")
      )
    }
  }
}

def page_remove_selected_cid() {
  def errors = []
  getManagedChildDevices().each { device ->
    if (device.deviceNetworkId.contains(":CID-")) {
      def device_name = getDeviceNamePart(device)
      if (input_cid_devices?.find { it == device_name }) {
        if (settings?.traceOutput) logTrace("removing CID device ${device.deviceNetworkId}")
        try {
          deleteManagedChildDevice(device.deviceNetworkId)
          input_cid_devices.remove(device_name)
          errors << "Success removing " + device_name
        } catch (e) {
          log.error "There was an error (${e}) when trying to delete the child device"
          errors << "Error removing " + device_name
        }
      }
    }
  }
  rebuildDeviceCaches()

  return dynamicPage(name: "page_remove_selected_cid", title: getText("page_remove_selected_cid_title")) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Remove Contact ID Virtual Devices")
    }
    section(secTitle("Results")) {
      paragraph getText("page_remove_selected_cid_info")
      errors.each { error -> paragraph(error) }
    }
  }
}

def page_add_new_cid() {
  return dynamicPage(name: "page_add_new_cid", title: getText("page_add_new_cid_title")) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Add New Contact ID Virtual Switch")
    }
    section(secTitle(getText("section_build_cid", buildcid()))) {
      input(
        name: "input_cid_number",
        type: "enum",
        required: true,
        multiple: false,
        options: cid_numbers,
        title: getText("input_cid_number_title"),
        description: getText("input_cid_number_desc"),
        submitOnChange: true
      )
    }
    if (input_cid_number) {
      if (input_cid_number == "0") {
        section {
          input(name: "input_cid_number_raw", type: "text", required: true, title: getText("input_cid_number_raw_title"), defaultValue: 110, submitOnChange: true)
        }
      }
      section(getText("section_cid_value", buildcidvalue())) {
        input(name: "input_cid_value", type: "text", required: true, title: getText("input_cid_value_title"), defaultValue: "???", submitOnChange: true)
      }
      section(getText("section_cid_partition", input_cid_partition)) {
        input(name: "input_cid_partition", type: "enum", required: true, defaultValue: 1, options: ['?', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9'], submitOnChange: true, title: getText("input_cid_partition_title"))
      }
      section(getText("section_cid_name")) {
        input(name: "input_cid_name", type: "text", required: false, defaultValue: '', submitOnChange: true, title: getText("input_cid_name_title"))
      }
      section(getText("section_cid_label")) {
        input(name: "input_cid_label", type: "text", required: false, defaultValue: '', submitOnChange: true, title: getText("input_cid_label_title"))
      }
      if ((input_cid_number && (input_cid_number != "0")) || input_cid_number_raw) {
        section("") {
          href(
            name: "href_add_new_cid_confirm",
            required: false,
            page: "page_add_new_cid_confirm",
            title: getText("page_add_new_cid_confirm_title", buildcidlabel() + "(" + buildcidnetworkid() + ")"),
            description: getText("href_add_new_cid_confirm_desc")
          )
        }
      }
    }
  }
}

def buildcid() { return (input_cid_number == "0") ? input_cid_number_raw : input_cid_number }
def buildcidname() { return input_cid_name ? "CID-${input_cid_name}" : buildcidnetworkid() }
def buildcidlabel() { return input_cid_label ? "CID-${input_cid_label}" : buildcidnetworkid() }
def buildcidnetworkid() { return "CID-${buildcid()}-${input_cid_partition}-${buildcidvalue()}" }
def buildcidvalue() { return input_cid_value }

def page_add_new_cid_confirm() {
  def errors = []
  def newcidlabel = buildcidlabel()
  def newcidname = buildcidname()
  def newcidnetworkid = buildcidnetworkid()

  def primary = getPrimaryDevice()
  if (!primary) {
    errors << "Error adding ${newcidlabel}: Primary device not found"
  } else {
    def d = getManagedChildDevice("${getChildKey()}:${newcidnetworkid}")
    if (!d) {
      def nd = primary.createChildDevice(
        "AlarmDecoder action button indicator",
        "${getChildKey()}:${newcidnetworkid}",
        [name: "${getChildKey()}:${newcidname}", label: "${sname} ${newcidlabel}", isComponent: false]
      )
      nd.sendEvent(name: "switch", value: "off")
      applyDeviceUiDefaults(nd)
      rebuildDeviceCaches()
      errors << "Success adding ${newcidlabel}"
    } else {
      errors << "Error adding ${newcidlabel}: Exists"
    }
  }

  return dynamicPage(name: "page_add_new_cid_confirm", title: buildcidlabel()) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("CID Device Result: <b>${buildcidlabel()}</b>")
    }
    section(secTitle("Status")) {
      paragraph getText("add_new_cid_confirm_info")
      errors.each { error -> paragraph(error) }
    }
  }
}

def page_rfx_management() {
  return dynamicPage(name: "page_rfx_management", title: getText("page_rfx_management_title")) {
    def found_devices = []
    getManagedChildDevices().each { device ->
      if (device.deviceNetworkId.contains(":RFX-")) {
        found_devices << getDeviceNamePart(device)
      }
    }
    section_no_save_note()
    section("") {
      paragraph bannerHtml("RFX Virtual Devices &nbsp;|&nbsp; Installed: <b>${found_devices.size()}</b>")
    }
    section(secTitle("Manage RFX Devices")) {
      if (found_devices.size()) {
        input(
          name: "input_rfx_devices",
          type: "enum",
          required: false,
          multiple: true,
          options: found_devices,
          title: getText("input_rfx_devices_title"),
          description: getText("input_rfx_devices_desc"),
          submitOnChange: true
        )
        if (input_rfx_devices) {
          href(
            name: "href_remove_selected_rfx",
            required: false,
            page: "page_remove_selected_rfx",
            title: getText("page_remove_selected_rfx_title"),
            description: getText("href_remove_selected_rfx_desc")
          )
        }
      }
    }
    section("") {
      href(
        name: "href_add_new_rfx",
        required: false,
        page: "page_add_new_rfx",
        title: getText("tap_here"),
        description: getText("page_add_new_rfx_desc", "")
      )
    }
  }
}

def page_remove_selected_rfx() {
  def errors = []
  getManagedChildDevices().each { device ->
    if (device.deviceNetworkId.contains(":RFX-")) {
      def device_name = getDeviceNamePart(device)
      if (input_rfx_devices?.find { it == device_name }) {
        if (settings?.traceOutput) logTrace("removing RFX device ${device.deviceNetworkId}")
        try {
          deleteManagedChildDevice(device.deviceNetworkId)
          input_rfx_devices.remove(device_name)
          errors << "Success removing " + device_name
        } catch (e) {
          log.error "There was an error (${e}) when trying to delete the child device"
          errors << "Error removing " + device_name
        }
      }
    }
  }
  rebuildDeviceCaches()

  return dynamicPage(name: "page_remove_selected_rfx", title: getText("page_remove_selected_rfx_title")) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Remove RFX Virtual Devices")
    }
    section(secTitle("Results")) {
      errors.each { error -> paragraph(error) }
    }
  }
}

def page_add_new_rfx() {
  return dynamicPage(name: "page_add_new_rfx", title: getText("page_add_new_rfx_title")) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Add New RFX Virtual Device")
    }
    section(secTitle(getText("section_build_rfx"))) {
      input(name: "input_rfx_label", type: "text", required: false, defaultValue: '', submitOnChange: true, title: getText("input_rfx_label"))
      input(name: "input_rfx_name", type: "text", required: false, defaultValue: '', submitOnChange: true, title: getText("input_rfx_name"))
    }
    section {
      input(name: "input_rfx_sn", type: "text", required: true, defaultValue: '000000', submitOnChange: true, title: getText("input_rfx_sn"))
      input(name: "input_rfx_bat", type: "text", required: true, defaultValue: '?', submitOnChange: true, title: getText("input_rfx_bat"))
      input(name: "input_rfx_supv", type: "text", required: true, defaultValue: '?', submitOnChange: true, title: getText("input_rfx_supv"))
      input(name: "input_rfx_loop0", type: "text", required: true, defaultValue: '1', submitOnChange: true, title: getText("input_rfx_loop0"))
      input(name: "input_rfx_loop1", type: "text", required: true, defaultValue: '?', submitOnChange: true, title: getText("input_rfx_loop1"))
      input(name: "input_rfx_loop2", type: "text", required: true, defaultValue: '?', submitOnChange: true, title: getText("input_rfx_loop2"))
      input(name: "input_rfx_loop3", type: "text", required: true, defaultValue: '?', submitOnChange: true, title: getText("input_rfx_loop3"))
    }
    section {
      href(
        name: "href_add_new_rfx_confirm",
        required: false,
        page: "page_add_new_rfx_confirm",
        title: getText("tap_here"),
        description: getText("page_add_new_rfx_desc", "${buildrfxlabel()} (${buildrfxnetworkid()})")
      )
    }
  }
}

def buildrfx() { return input_rfx_sn }
def buildrfxname() { return input_rfx_name ? "RFX-${input_rfx_name}" : buildrfxnetworkid() }
def buildrfxlabel() { return input_rfx_label ? "RFX-${input_rfx_label}" : buildrfxnetworkid() }
def buildrfxnetworkid() { return "RFX-${buildrfx()}-${buildrfxvalue()}" }
def buildrfxvalue() { return "${input_rfx_bat}-${input_rfx_supv}-${input_rfx_loop0}-${input_rfx_loop1}-${input_rfx_loop2}-${input_rfx_loop3}" }

def page_add_new_rfx_confirm() {
  def errors = []
  def newrfxlabel = buildrfxlabel()
  def newrfxname = buildrfxname()
  def newrfxnetworkid = buildrfxnetworkid()

  def primary = getPrimaryDevice()
  if (!primary) {
    errors << "Error adding ${newrfxlabel}: Primary device not found"
  } else {
    def d = getManagedChildDevice("${getChildKey()}:${newrfxnetworkid}")
    if (!d) {
      def nd = primary.createChildDevice(
        "AlarmDecoder action button indicator",
        "${getChildKey()}:${newrfxnetworkid}",
        [name: "${getChildKey()}:${newrfxname}", label: "${sname} ${newrfxlabel}", isComponent: false]
      )
      nd.sendEvent(name: "switch", value: "off")
      applyDeviceUiDefaults(nd)
      rebuildDeviceCaches()
      errors << "Success adding ${newrfxlabel}"
    } else {
      errors << "Error adding ${newrfxlabel}: Exists"
    }
  }

  return dynamicPage(name: "page_add_new_rfx_confirm", title: buildrfxlabel()) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("RFX Device Result: <b>${buildrfxlabel()}</b>")
    }
    section(secTitle("Status")) {
      errors.each { error -> paragraph(error) }
    }
  }
}

def page_select_device() {
  discover_alarmdecoder()

  def found_devices = [:]
  getDevices().each { k, v ->
    if (settings?.debugOutput) logDebug "page_select: ${v}"
    def ip = convertHexToIP(v.ip)
    found_devices["${v.ip}:${v.port}"] = "AlarmDecoder @ ${ip}"
  }

  def soleKey = (found_devices.size() == 1) ? found_devices.keySet().iterator().next() : null
  if (!input_selected_devices && soleKey) {
    app.updateSetting("input_selected_devices", [value: soleKey, type: "enum"])
  }

  return dynamicPage(
    name: "page_select_device",
    title: getText("page_select_device_title"),
    install: false,
    nextPage: "page_discover"
  ) {
    section("") {
      paragraph bannerHtml("Discover Local AlarmDecoder Appliance &nbsp;|&nbsp; Found: <b>${found_devices.size()}</b>")
    }
    section(secTitle("Discovered Devices (scanning...)")) {
      input(
        name: "input_selected_devices",
        type: "enum",
        required: false,
        title: getText("input_selected_devices_title", found_devices.size() ?: 0),
        multiple: false,
        defaultValue: soleKey,
        submitOnChange: true,
        options: found_devices
      )
    }
  }
}

def page_discover() {
  discover_alarmdecoder()

  def found_devices = [:]
  getDevices().each { k, v ->
    def ip = convertHexToIP(v.ip)
    found_devices["${v.ip}:${v.port}"] = "AlarmDecoder @ ${ip}"
  }

  def selectedDevice = input_selected_devices
  boolean autoSelected = false
  if (!selectedDevice && found_devices.size() == 1) {
    selectedDevice = found_devices.keySet().iterator().next()
    app.updateSetting("input_selected_devices", [value: selectedDevice, type: "enum"])
    autoSelected = true
  }

  return dynamicPage(name: "page_discover", title: getText("page_discover_title"), install: false, nextPage: (selectedDevice ? "page_setup_zones" : null)) {
    section("") {
      paragraph bannerHtml("Step 1 of 2 — Connect to Your AlarmDecoder Appliance")
    }
    def section_select_device_heading = ""
    if (selectedDevice) {
      def d = getDevices().find { k, v -> "${v.ip}:${v.port}" == "${selectedDevice}" }
      def dni = getDeviceKey(d?.value?.ip, d?.value?.port)
      def urn = getHostAddressFromDNI(selectedDevice)
      section_select_device_heading = getText(
        "page_discover_section_selected_device",
        "\ndni: ${dni}\nurn: ${urn}\nssdpPath: ${d?.value?.ssdpPath}\nmac: ${d?.value?.mac}\nusn: ${d?.value?.ssdpUSN}"
      )
      section("") {
        def autoNote = autoSelected ? "<b>Auto-selected the only discovered appliance</b> (${urn}). " : ""
        paragraph "<div style='background:#EEF5FC;border-left:4px solid #2C73B8;padding:6px 10px;border-radius:3px;font-size:12px;'>${autoNote}Enter your required AlarmDecoder API key and alarm code below, then click <b>Next</b> to create <b>AlarmDecoder UI</b> and import your zones.</div>"
      }
    }
    section(secTitle(section_select_device_heading ?: "Select AlarmDecoder Appliance")) {
      href(
        name: "href_confirm_discover_update",
        title: selectedDevice ? "Change Selected Appliance" : getText("tap_here"),
        description: getText("page_select_device_desc"),
        required: false,
        page: "page_select_device"
      )
    }
    if (selectedDevice) {
      section(secTitle("AlarmDecoder API & Panel Settings")) {
        input(name: "setup_api_key", type: "password", required: true, title: "API Key (required to fetch status & import zones)")
        input(name: "setup_user_code", type: "password", required: true, title: "Alarm Code (required for arm/disarm commands)")
        input(name: "setup_panel_type", type: "enum", required: true, options: ["ADEMCO", "DSC"], defaultValue: "ADEMCO", title: "Panel Type")
      }
      section(secTitle(getText("section_mon_integration"))) {
        input(name: "hsmSyncMode", type: "enum", options: HSM_SYNC_OPTIONS, defaultValue: getHsmSyncMode(), required: false, title: getText("hsmSyncModeTitle"))
      }
      section(secTitle(getText("section_zone_sensor_settings"))) {
        input(name: "defaultSensorToClosed", type: "bool", defaultValue: true, title: getText("defaultSensorToClosed"))
      }
    }
  }
}

def page_setup_zones() {
  if (input_selected_devices && !getPrimaryDevice()) {
    initSubscriptions()
    addExistingDevices()
  }
  def primary = getPrimaryDevice()
  if (primary) {
    boolean updatedCreds = false
    if (settings?.setup_api_key) {
      primary.updateSetting("api_key", [value: settings.setup_api_key.toString().trim(), type: "password"])
      app.removeSetting("setup_api_key")
      updatedCreds = true
    }
    if (settings?.setup_user_code) {
      primary.updateSetting("user_code", [value: settings.setup_user_code.toString().trim(), type: "password"])
      app.removeSetting("setup_user_code")
      updatedCreds = true
    }
    if (settings?.setup_panel_type) {
      primary.updateSetting("panel_type", [value: settings.setup_panel_type.toString(), type: "enum"])
    }
    if (updatedCreds) {
      primary.subscribeNotifications()
      primary.refresh()
    }
  }
  state.syncZonesNeedsFetch = true
  state.syncReturnPage = "page_setup_zones"
  def zoneCount = getExistingZoneChildrenByNum().size()
  boolean hasApiKey = primary?._get_api_key() ? true : false

  return dynamicPage(name: "page_setup_zones", title: "Setup Options & Import Zones", install: true, uninstall: false) {
    section("") {
      paragraph bannerHtml("Step 2 of 2 — <b>AlarmDecoder UI</b> is ready (${state.urn ?: getDeviceKey()}) &nbsp;|&nbsp; Zones imported: <b>${zoneCount}</b>")
      if (!hasApiKey) {
        paragraph "<div style='background:#FFF8E6;border-left:4px solid #F0AD4E;padding:6px 10px;border-radius:3px;font-size:12px;'><b>No API key entered yet.</b> Press <b>Back</b> to enter it (or set it on <b>AlarmDecoder UI</b> after clicking <b>Done</b>) before importing zones.</div>"
      } else if (zoneCount == 0) {
        paragraph "<div style='background:#FFF8E6;border-left:4px solid #F0AD4E;padding:6px 10px;border-radius:3px;font-size:12px;'><b>Warning — no child zone devices imported yet.</b> Choose your options below, then run <b>Sync Zones from AlarmDecoder Server</b> at the bottom of this page to create your child zone devices. (If you click <b>Done</b> now, only <b>AlarmDecoder UI</b> will exist until you sync later.)</div>"
      } else {
        paragraph "<div style='background:#EEF5FC;border-left:4px solid #2C73B8;padding:6px 10px;border-radius:3px;font-size:12px;'>Zones imported! Review your options below, then click <b>Done</b> to finish setup (or re-run <b>Sync Zones</b> at the bottom).</div>"
      }
    }
    section(secTitle("Device Display & Room Assignment")) {
      def setupRoomOptions = fetchHubRooms()
      input(
        name: "deviceRoomId",
        type: "enum",
        title: "Assign all AlarmDecoder Pro devices to Room (Optional)",
        options: setupRoomOptions,
        required: false
      )
      paragraph "<span style='font-size:12px;color:#555;'>Automatically sets each device's <b>Default Current State</b> and assigns the selected Room when you click <b>Done</b> or sync zones. <i>(Requires Hub Login Security off.)</i></span>"
    }
    section(secTitle("Panel Action Button Switches (Optional)")) {
      input(
        name: "panelActionButtons",
        type: "enum",
        title: "Optional switch children to create for Dashboards, HomeKit, or Rules",
        options: PANEL_ACTION_BUTTONS,
        multiple: true,
        required: false
      )
    }
    section(secTitle("Pet Safety ArmAway Override")) {
      input "petSafetySwitch", "capability.switch",
        title: "Optional: Designate a switch when ON will override armAway to armStay state.",
        multiple: false
    }
    section(secTitle("Notifications (Optional)")) {
      input name: "notificationDevice", type: "capability.notification", title: "Send Error & Low Battery Notifications (e.g. Pushover)", multiple: true
      input name: "notifyLowBattery", type: "bool", title: "Notify on RFX low battery (once per 24h per sensor)", defaultValue: true
      input name: "alarmNotificationDevice", type: "capability.notification", title: "Send Intrusion & Fire Alarm Notifications (e.g. Pushover / Twilio — optional; defaults to above if blank)", multiple: true, required: false
      input name: "notifyOnAlarm", type: "bool", title: "Notify when panel enters or clears Alarm / Fire state", defaultValue: true
    }
    section(secTitle(getText("section_zone_provisioning"))) {
      href(
        name: "href_setup_sync_zones",
        title: "Sync Zones from AlarmDecoder Server",
        required: false,
        description: "Fetch zones from /api/v1/zones, verify device types, and create child zone devices.",
        page: "page_sync_zones"
      )
    }
  }
}

def page_relink_update(params) {
  def message = ""
  def errors = []

  return dynamicPage(name: "page_relink_update", title: getText("page_relink_update_title")) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Update Service Settings / Re-link Appliance")
    }
    if (params?.confirm) {
      message = getText("info_relink_update_done")
      initSubscriptions()

      def dkey = getDeviceKey()
      def newPrimaryKey = params?.dni
      def newIpHex = newPrimaryKey.contains("-") ? newPrimaryKey.tokenize("-").last() : newPrimaryKey
      def newChildKey = "AD-${app.id}-${newIpHex}"
      def urn = params?.urn
      def ssdpPath = params?.ssdpPath
      def mac = params?.mac
      def uuid = params?.uuid

      def primary = getChildDevice(dkey)
      state.ip = newIpHex
      state.urn = urn
      state.primaryMac = mac

      try {
        if (primary) {
          primary.updateDataValue("mac", mac)
          primary.updateDataValue("urn", urn)
          primary.updateDataValue("ssdpUSN", uuid)
          primary.updateDataValue("ssdpPath", ssdpPath)
          primary.getAllZoneChildDevices()?.each { child ->
            def suffix = child.deviceNetworkId.split(":").last().trim()
            child.setDeviceNetworkId("${newChildKey}:${suffix}")
          }
          primary.setDeviceNetworkId(newIpHex)
        }
        rebuildDeviceCaches()
        errors << "Success updating ${dkey} to ${newPrimaryKey}"
      } catch (e) {
        log.error "There was an error (${e}) when trying to relink device ${dkey} to ${newPrimaryKey}"
        errors << "Error relinking ${dkey} to ${newPrimaryKey}"
      }
    } else {
      def d = getChildDevice(getDeviceKey())
      if (!d) {
        log.warn "page_relink_update: Could not find primary device for '${getDeviceKey()}'."
        return
      }
      section(getText(
        "page_relink_section_active_device",
        "\ndni: ${getDeviceKey()}\nurn: ${d.getDeviceDataByName("urn")}\nssdpPath: ${d.getDeviceDataByName("ssdpPath")}\nmac: ${d.getDeviceDataByName("mac")}\nusn: ${d.getDeviceDataByName("ssdpUSN")}"
      )) {
        href(name: "href_select_device_relink_update", title: getText("tap_here"), description: getText("page_select_device_desc"), required: false, page: "page_select_device")
      }

      d = getDevices().find { k, v -> "${v.ip}:${v.port}" == "${input_selected_devices}" }
      if (d) {
        def dni = getDeviceKey(d.value.ip, d.value.port)
        def urn = getHostAddressFromDNI(input_selected_devices)
        section(getText(
          "page_relink_section_selected_device",
          "\ndni: ${dni}\nurn: ${urn}\nssdpPath: ${d.value.ssdpPath}\nmac: ${d.value.mac}\nusn: ${d.value.ssdpUSN}"
        )) {
          href(
            name: "href_confirm_relink_update",
            title: getText("tap_here"),
            description: getText("info_confirm_relink_update", "${urn}"),
            required: false,
            page: "page_relink_update",
            params: [confirm: true, dni: dni, urn: urn, ssdpPath: d.value.ssdpPath, mac: d.value.mac, uuid: d.value.ssdpUSN]
          )
        }
      }

      section(secTitle(getText("section_monitor_integration"))) {
        input(name: "hsmSyncMode", type: "enum", options: HSM_SYNC_OPTIONS, defaultValue: getHsmSyncMode(), required: false, submitOnChange: true, title: getText("hsmSyncModeTitle"))
      }
      section(secTitle(getText("section_zone_sensor_settings"))) {
        input(name: "defaultSensorToClosed", type: "bool", defaultValue: true, submitOnChange: true, title: getText("defaultSensorToClosed"))
      }
    }
    section("") {
      paragraph message
      errors.each { error -> paragraph(error) }
    }
  }
}

/*** Standard service callbacks ***/

def installed() {
  if (settings?.traceOutput) logTrace "installed"
  if (settings?.debugOutput) logDebug "Installed with settings: ${settings}"
  initialize()
}

def updated() {
  if (settings?.traceOutput) logTrace "updated"
  if (settings?.debugOutput) logDebug "Updated with settings: ${settings}"
  initialize()
}

def uninstalled() {
  if (settings?.traceOutput) logTrace "uninstalled"
  unschedule()
  getManagedChildDevices().each {
    try {
      if (settings?.debugOutput) logDebug "deleting zone/child device: ${it.deviceNetworkId}"
      deleteManagedChildDevice(it.deviceNetworkId)
    } catch (Exception e) {
      log.error "exception while deleting managed child device: ${e}"
    }
  }
  getAllChildDevices().each {
    try {
      if (settings?.debugOutput) logDebug "deleting primary device: ${it.deviceNetworkId}"
      deleteChildDevice(it.deviceNetworkId)
    } catch (Exception e) {
      log.error "exception while uninstalling: ${e}"
    }
  }
}

def initialize() {
  if (settings?.traceOutput) logTrace "initialize"
  unsubscribe()
  unschedule()

  state.lastMONStatus = null
  state.lastAlarmDecoderStatus = null

  initSubscriptions()

  if (input_selected_devices) {
    addExistingDevices()
  }

  syncPanelActionButtonChildren()
  rebuildDeviceCaches()
  applyDefaultsToAllDevices()

  if (settings?.infoOutput) runIn(1800, "infoOff", [overwrite: true])
  if (settings?.debugOutput) runIn(1800, "debugOff", [overwrite: true])
  if (settings?.traceOutput) runIn(1800, "traceOff", [overwrite: true])

  def primary = getChildDevice(getDeviceKey())
  if (primary) {
    if (settings?.debugOutput) logDebug "initialize: Found device refresh subscription."
    primary.subscribeNotifications()
  }
}

/*** Cached Device Lookups ***/

def rebuildDeviceCaches() {
  def zoneMap = [:]
  def serialMap = [:]
  def rfxList = []
  def cidList = []
  def primary = getPrimaryDevice()
  def primaryMac = primary?.getDataValue("mac")

  getManagedChildDevices().each { dev ->
    def dni = dev.deviceNetworkId

    def invert = (dev.getDataValue("invert") == "true")

    if (dni.contains(":switch")) {
      def serial = dev.getDataValue("serial")
      def zoneLoopVal = dev.getDataValue("zoneLoop")
      if (serial && serial != "null") {
        if (!serialMap.containsKey(serial)) serialMap[serial] = []
        serialMap[serial] << [
          dni       : dni,
          zoneLoop  : zoneLoopVal,
          tamperLoop: dev.getDataValue("tamperLoop"),
          invert    : invert
        ]
      }
      // Keep zone in zoneMap if no serial OR if serial is metadata/battery-only (no zoneLoop configured)
      if (!serial || serial == "null" || !zoneLoopVal || zoneLoopVal == "null") {
        def zone = dev.getDataValue("zone")
        if (zone && zone != "null") {
          def normZone = normalizeZoneKey(zone)
          if (!zoneMap.containsKey(normZone)) zoneMap[normZone] = []
          zoneMap[normZone] << [dni: dni, invert: invert]
        }
      }
    } else if (dni.contains(":RFX-")) {
      def sp = getDeviceNamePart(dev).split("-")
      if (sp.size() >= 8) {
        rfxList << [
          dni   : dni,
          prefix: "${sp[0]}-${sp[1]}-",
          bat   : (sp[2] == "1"),
          supv  : (sp[3] == "1"),
          l0    : (sp[4] == "1"),
          l1    : (sp[5] == "1"),
          l2    : (sp[6] == "1"),
          l3    : (sp[7] == "1"),
          invert: invert
        ]
      }
    } else if (dni.contains(":CID-")) {
      def match = getDeviceNamePart(dev).replace("?", ".")
      cidList << [dni: dni, regex: match, invert: invert]
    }
  }

  state.primaryMac = primaryMac
  state.zoneDeviceMap = zoneMap
  state.serialDeviceMap = serialMap
  state.rfxDniList = rfxList
  state.cidDniList = cidList

  if (settings?.debugOutput) {
    logDebug "rebuildDeviceCaches: zones=${zoneMap.size()}, serials=${serialMap.size()}, rfx=${rfxList.size()}, cid=${cidList.size()}, primaryMac=${primaryMac}"
  }
}

/*** Direct Appliance -> App Handlers (No Synthetic Event Bounce) ***/

def handleZonesChanged(List newFaults, List clearedFaults) {
  newFaults?.each { zone ->
    updateZoneByNumber(zone, "on", "zoneOn")
  }
  clearedFaults?.each { zone ->
    updateZoneByNumber(zone, "off", "zoneOff")
  }
}

private String getHsmSyncMode() {
  if (settings?.hsmSyncMode) return settings.hsmSyncMode.toString()
  // Backwards compatibility for installs using legacy boolean settings
  if (settings?.monIntegration == true) {
    return (settings?.monChangeStatus == true) ? "bidirectional" : "hsmToPanel"
  }
  return "off"
}

def handleAlarmStatusChanged(String alarmStatus) {
  def syncMode = getHsmSyncMode()
  if (!(syncMode in ["bidirectional", "panelToHsm"])) return

  long nowMs = now()
  def lastStatus = atomicState.lastStatusNotify ?: [:]
  if (lastStatus.status == alarmStatus && lastStatus.ts && (nowMs - (lastStatus.ts as Long)) < STATUS_DEDUPE_MS) {
    if (settings?.debugOutput) {
      logDebug "handleAlarmStatusChanged: Suppressing duplicate '${alarmStatus}' (${nowMs - (lastStatus.ts as Long)} ms since last)."
    }
    return
  }
  atomicState.lastStatusNotify = [status: alarmStatus, ts: nowMs]

  if (settings?.debugOutput) {
    logDebug "handleAlarmStatusChanged: ${state.lastAlarmDecoderStatus} -> ${alarmStatus}"
  }
  state.lastAlarmDecoderStatus = alarmStatus

  def msg = ""
  def nstate = ""
  switch (alarmStatus) {
    case "stay":  msg = "armHome"; nstate = "armedHome"; break
    case "away":  msg = "armAway"; nstate = "armedAway"; break
    case "night": msg = "armNight"; nstate = "armedNight"; break
    case "off":   msg = "disarm"; nstate = "disarmed"; break
    default: return
  }

  state.lastMONStatus = nstate
  sendLocationEvent(name: "hsmSetArm", value: msg)
}

def handlePanelDisarmed(List faultedZones = []) {
  def tracked = state.rfxArmedUpdatedDnis
  if (!tracked) return
  def faultSet = (faultedZones ?: []).collect { normalizeZoneKey(it) } as Set
  tracked.each { dni ->
    def cd = getManagedChildDevice(dni)
    if (!cd) return
    def zKey = normalizeZoneKey(cd.getDataValue("zone"))
    if (!(zKey in faultSet)) {
      _sendEventTranslate(cd, "off", false)
    }
  }
  state.rfxArmedUpdatedDnis = []
}

def handleCidEvent(String rawMessage) {
  if (!rawMessage) return
  if (settings?.infoOutput) log.info "handleCidEvent ${rawMessage}"

  def parts = rawMessage.split(',')
  if (parts.size() < 3) return

  def cidstate = (parts[2][-4..-4] == "1") ? "on" : "off"
  def cidnum = parts[2][-3..-1]
  def cidvalue = parts[0].split(':')[1]
  def partition = parts[1].toInteger()
  def device_name = "CID-${cidnum}-${partition}-${cidvalue}"

  def cidList = state.cidDniList
  if (cidList == null) {
    rebuildDeviceCaches()
    cidList = state.cidDniList ?: []
  }

  boolean sent = false
  cidList.each { entry ->
    if (device_name =~ entry.regex) {
      def cd = getManagedChildDevice(entry.dni)
      if (cd) {
        _sendEventTranslate(cd, cidstate, false, entry.invert)
        sent = true
      }
    }
  }

  if (!sent && settings?.debugOutput) {
    logDebug "handleCidEvent: No matching device for '${device_name}'."
  }
}

def handleRfxEvent(String eventMessage) {
  if (!eventMessage) return
  def parts = eventMessage.split(':')
  if (parts.size() < 7) return

  def sn = parts[0]
  def bat = parts[1]
  def supv = parts[2]
  def loop0 = parts[3]
  def loop1 = parts[4]
  def loop2 = parts[5]
  def loop3 = parts[6]

  if (settings?.debugOutput) {
    logDebug "handleRfxEvent sn:${sn} bat:${bat} supv:${supv} loops:${loop0},${loop1},${loop2},${loop3}"
  }

  if (state.serialDeviceMap == null || state.rfxDniList == null) {
    rebuildDeviceCaches()
  }

  // Auto-learn SN <-> zone correlation on non-supervision RFX trips (even if serial is not configured)
  long eventNowMs = now()
  boolean isLoopActive = (loop0 == "1" || loop1 == "1" || loop2 == "1" || loop3 == "1")
  if (supv == "0" && isLoopActive) {
    state.lastRfxTrip = [sn: sn, ts: eventNowMs]
    def lfzTrip = state.lastFaultedZone
    if (lfzTrip?.ts) {
      long ageMs = eventNowMs - (lfzTrip.ts as Long)
      if (ageMs >= 0 && ageMs <= RFX_CORRELATION_WINDOW_MS) {
        recordRfxCorrelation(sn, lfzTrip.zone, lfzTrip.padded, lfzTrip.label)
      }
    }
  }

  // Serial-mapped zone sensors: update zone state, tamper, and low_battery only (no last_checkin DB churn)
  def serialEntries = state.serialDeviceMap?.get(sn)
  if (serialEntries) {
    boolean isLowBat = (bat == "1")

    serialEntries.each { entry ->
      def cd = getManagedChildDevice(entry.dni)
      if (!cd) return

      def zoneLoop = entry.zoneLoop
      if (zoneLoop != null && zoneLoop != "null") {
        boolean active = (zoneLoop == "1" && loop0 == "1") ||
                         (zoneLoop == "2" && loop1 == "1") ||
                         (zoneLoop == "3" && loop2 == "1") ||
                         (zoneLoop == "4" && loop3 == "1")
        _sendEventTranslate(cd, active ? "on" : "off", false, entry.invert)
      } else if (settings?.trackRfxWhileArmed == true && supv == "0" && getPrimaryDevice()?.getStateValue("armed") == true) {
        // Opt-in: track confirmed/enrolled RFX sensors while panel is armed (e.g., bypassed interior followers)
        _sendEventTranslate(cd, isLoopActive ? "on" : "off", false, entry.invert)
        def tracked = (state.rfxArmedUpdatedDnis instanceof List) ? state.rfxArmedUpdatedDnis : []
        if (isLoopActive && !(entry.dni in tracked)) {
          tracked << entry.dni
          state.rfxArmedUpdatedDnis = tracked
        } else if (!isLoopActive && (entry.dni in tracked)) {
          tracked.remove(entry.dni)
          state.rfxArmedUpdatedDnis = tracked
        }
      }

      def tamperLoop = entry.tamperLoop
      if (tamperLoop != null && tamperLoop != "null") {
        def tamperVal = ((tamperLoop == "1" && loop0 == "1") ||
                         (tamperLoop == "2" && loop1 == "1") ||
                         (tamperLoop == "3" && loop2 == "1") ||
                         (tamperLoop == "4" && loop3 == "1")) ? "detected" : "clear"
        if (cd.currentValue("tamper") != tamperVal) {
          cd.sendEvent(name: "tamper", value: tamperVal)
        }
      }

      if (cd.currentValue("low_battery") != isLowBat) {
        cd.sendEvent(name: "low_battery", value: isLowBat)
      }
    }
  }

  // Throttled low-battery notification (once per 24h) — known/enrolled serials only to ignore RF bit-flip noise
  def lowBatMap = state.rfxLowBatLastNotified ?: [:]
  if (bat == "1") {
    def labels = serialEntries?.collect { getManagedChildDevice(it.dni)?.displayName }?.findAll { it }
    if (!labels) {
      if (settings?.debugOutput) {
        logDebug "handleRfxEvent: Ignoring bat:1 from unknown/unenrolled RFX SN: ${sn} (likely RF noise)."
      }
    } else if (settings?.notifyLowBattery != false && notificationDevice) {
      long nowMs = now()
      Long lastSent = lowBatMap[sn] as Long
      if (!lastSent || (nowMs - lastSent) >= LOW_BAT_NOTIFY_COOLDOWN_MS) {
        lowBatMap[sn] = nowMs
        state.rfxLowBatLastNotified = lowBatMap
        def msg = "AlarmDecoder: Low battery detected on ${labels.join(', ')} (SN: ${sn}). Please replace battery."
        log.warn msg
        sendNotification(msg)
      }
    }
  } else if (lowBatMap.containsKey(sn)) {
    lowBatMap.remove(sn)
    state.rfxLowBatLastNotified = lowBatMap
    if (settings?.infoOutput) log.info "AlarmDecoder: Low battery cleared on RFX sensor SN: ${sn}."
  }

  def rfxList = state.rfxDniList
  if (rfxList) {
    def device_name = "RFX-${sn}-${bat}-${supv}-${loop0}-${loop1}-${loop2}-${loop3}"
    rfxList.each { entry ->
      if (device_name.startsWith(entry.prefix)) {
        boolean hit = (entry.bat && bat == "1") ||
                      (entry.supv && supv == "1") ||
                      (entry.l0 && loop0 == "1") ||
                      (entry.l1 && loop1 == "1") ||
                      (entry.l2 && loop2 == "1") ||
                      (entry.l3 && loop3 == "1")
        def cd = getManagedChildDevice(entry.dni)
        if (cd) {
          _sendEventTranslate(cd, hit ? "on" : "off", false, entry.invert)
        }
      }
    }
  }
}

/*** Event handlers ***/

def locationHandler(evt) {
  def desc = evt?.description
  if (!desc) return

  // Fast reject unrelated hub location events before parsing or Base64 decoding
  def expectedMac = state.primaryMac
  boolean isSsdp = desc.contains(SSDPTERM)
  if (!isSsdp && expectedMac && !desc.contains("mac:${expectedMac}")) {
    return
  }

  if (settings?.traceOutput) logTrace "locationHandler: name='${evt.name}'"

  def parsedEvent = parseEventMessage(desc, isSsdp ? null : expectedMac)
  if (!parsedEvent || parsedEvent.skipped) return

  if (parsedEvent.ssdpTerm?.contains(SSDPTERM)) {
    def ct = now()
    if (settings?.debugOutput) logDebug "locationHandler: received ssdpTerm match."

    parsedEvent.hubId = evt?.hubId
    parsedEvent.ts = ct

    def alarmdecoders = getDevices()
    def garbage = []
    alarmdecoders.each { k, v ->
      if (v.ts) {
        if ((ct - v.ts) / 1000 > 300) {
          log.warn "locationHandler: removing expired ssdp discovery: mac:${v.mac} ip:${v.ip}"
          garbage << k
        }
      } else {
        v.ts = ct
      }
    }
    garbage.each { k -> alarmdecoders.remove(k) }

    alarmdecoders[parsedEvent.ssdpUSN.toString()] = parsedEvent
    if (settings?.debugOutput) logDebug "locationHandler: alarmdecoders found: ${alarmdecoders.size()}"
    return
  }

  def type = parsedEvent.contenttype
  if (type?.contains("xml") && parsedEvent.body) {
    def d = getChildDevice(getDeviceKey())
    if (d && d.getDataValue("mac") == parsedEvent.mac) {
      if (settings?.debugOutput) logDebug "locationHandler: XML push matched primary device."
      d.parse_xml(parsedEvent.body)?.each { e -> d.sendEvent(e) }
      return
    }
  }
}

def webserviceUpdate() {
  if (settings?.traceOutput) logTrace "webserviceUpdate"
  refresh_alarmdecoders()
  return [status: "OK"]
}

def syncActionButtonState(String key, String value) {
  if (!key || !value) return
  def cd = getManagedChildDevice("${getChildKey()}:${key}")
  if (cd && cd.currentValue("switch") != value) {
    _sendEventTranslate(cd, value, false)
  }
}

private void syncPanelActionButtonChildren() {
  def primary = getPrimaryDevice()
  if (!primary) return

  def selected = []
  if (settings?.panelActionButtons instanceof Collection) {
    selected = settings.panelActionButtons.collect { it.toString() }
  } else if (settings?.panelActionButtons) {
    selected = [settings.panelActionButtons.toString()]
  }
  def selectedSet = selected as Set

  // Remove any previously created panel action buttons that are no longer selected
  PANEL_ACTION_BUTTONS.keySet().each { key ->
    if (!(key in selectedSet)) {
      def dni = "${getChildKey()}:${key}"
      def existing = getManagedChildDevice(dni)
      if (existing) {
        try {
          deleteManagedChildDevice(dni)
          if (settings?.infoOutput) log.info "AlarmDecoder: Removed panel action button switch '${existing.label}'."
        } catch (Exception e) {
          log.error "AlarmDecoder: Error removing panel action button '${dni}': ${e.message}"
        }
      }
    }
  }

  // Create any newly selected panel action buttons and initialize from current panel state
  def alarmStatus = primary.currentValue("alarmStatus")
  def armed = (primary.currentValue("armed") == "armed")
  def exitOn = (primary.currentValue("exit") == "on")
  def chimeOn = (primary.currentValue("chime") == "on")
  def alarming = (primary.currentValue("alarming") == "on")
  def fireOn = (primary.currentValue("fireDetected") == "detected")

  selectedSet.each { key ->
    if (!PANEL_ACTION_BUTTONS.containsKey(key)) return
    def dni = "${getChildKey()}:${key}"
    def dev = getManagedChildDevice(dni)
    boolean created = false
    if (!dev) {
      try {
        def label = PANEL_ACTION_BUTTONS[key]
        dev = primary.createChildDevice(
          "AlarmDecoder action button indicator",
          dni,
          [name: dni, label: label, isComponent: false]
        )
        created = true
      } catch (Exception e) {
        log.error "AlarmDecoder: Error creating panel action button '${key}': ${e.message}"
      }
    }
    if (dev) {
      def initVal = "off"
      switch (key) {
        case "armAway":   initVal = (alarmStatus == "away") ? "on" : "off"; break
        case "armStay":   initVal = (alarmStatus == "stay") ? "on" : "off"; break
        case "armNight":  initVal = (alarmStatus == "night") ? "on" : "off"; break
        case "disarm":    initVal = armed ? "on" : "off"; break
        case "exit":      initVal = exitOn ? "on" : "off"; break
        case "chimeMode": initVal = chimeOn ? "on" : "off"; break
        case "alarmBell": initVal = alarming ? "on" : "off"; break
        case "alarmFire": initVal = fireOn ? "on" : "off"; break
      }
      if (created || dev.currentValue("switch") != initVal) {
        _sendEventTranslate(dev, initVal, false)
      }
      if (created) {
        applyDeviceUiDefaults(dev)
      }
      if (created && settings?.infoOutput) {
        log.info "AlarmDecoder: Created panel action button switch '${dev.label}' (${initVal})."
      }
    }
  }
}

def actionButton(id) {
  if (!id) return
  def cd = getManagedChildDevice("${id}")
  if (id.contains(":CID-") && cd) {
    _sendEventTranslate(cd, "off", false)
    return
  }
  if (!id.contains(":")) return
  def key = id.split(":").last().trim()
  def primary = getPrimaryDevice()
  if (!primary) return
  switch (key) {
    case "armAway":    primary.arm_away(); break
    case "armStay":    primary.arm_stay(); break
    case "armNight":   primary.arm_night(); break
    case "armInstant": primary.arm_instant(); break
    case "disarm":     primary.disarm(); break
    case "exit":       primary.exit(); break
    case "chimeMode":  primary.chime(); break
    case "alarmFire":  primary.fire(); break
    case "alarmPanic": primary.panic(); break
    case "alarmAUX":   primary.aux(); break
    case "alarmBell":
      if (cd) _sendEventTranslate(cd, "off", false)
      break
  }
}

/*** Zone Provisioning (AlarmDecoder WebApp /api/v1/zones Sync) ***/

private String normalizeZoneKey(def z) {
  def s = z?.toString()?.trim()
  return s?.isInteger() ? s.toInteger().toString() : s
}

private String inferZoneTypeStrict(String desc) {
  def upper = (desc ?: "").toUpperCase()
  if (upper.contains("MOTION") || upper.contains("PIR")) return "motion"
  if (upper.contains("FIRE") || upper.contains("SMOKE")) return "smoke"
  if (upper.contains("GLASS") || upper.contains("SHOCK") || upper.contains("BREAK")) return "shock"
  if (upper.contains("CARBON") || upper =~ /\bCO\b/) return "co"
  if (upper.contains("DOOR") || upper.contains("WINDOW") || upper.contains("ENTRY") ||
      upper.contains("PATIO") || upper.contains("GARAGE") || upper.contains("CONTACT") ||
      upper.contains("SAFE") || upper.contains("CABINET") || upper.contains("GATE") ||
      upper.contains("HATCH")) return "contact"
  return null
}

private String driverNameToZoneType(String driverName) {
  def match = ZONE_DRIVER_MAP.find { k, v -> v.equalsIgnoreCase(driverName ?: "") }
  return match ? match.key : null
}

private String formatZoneName(String raw) {
  if (!raw) return ""
  return raw.tokenize(" ")*.toLowerCase()*.capitalize().join(" ").replace("- ", "")
}

private String extractSerialFromText(String text) {
  if (!text) return null
  def m = (text =~ /(?i)\bA?(\d{3})-(\d{4})\b/)
  if (m.find()) return "${m.group(1)}${m.group(2)}"
  def m2 = (text =~ /\b(\d{7})\b/)
  if (m2.find()) return m2.group(1)
  return null
}

private Map getZoneTypeOptions() {
  return [
    "contact": "Contact Sensor",
    "motion" : "Motion Detector",
    "shock"  : "Shock / Glass Sensor",
    "smoke"  : "Smoke / Fire Alarm",
    "co"     : "Carbon Monoxide Detector",
    "skip"   : "Ignore / Do Not Create"
  ]
}

private Map fetchZonesFromServer() {
  def primary = getPrimaryDevice()
  if (!primary) {
    return [ok: false, error: "Primary AlarmDecoder UI device not found."]
  }
  def urn = primary.getDataValue("urn")
  def apiKey = primary._get_api_key()
  if (!urn || !apiKey) {
    return [ok: false, error: "Missing AlarmDecoder server address (urn) or API key on AlarmDecoder UI."]
  }

  def params = [
    uri        : "http://${urn}/api/v1/zones?apikey=${apiKey}",
    contentType: "application/json",
    timeout    : 10
  ]

  try {
    def parsed = null
    httpGet(params) { resp ->
      parsed = resp?.data
    }
    if (parsed == null) {
      return [ok: false, error: "Empty response from /api/v1/zones."]
    }

    def rawList = null
    if (parsed instanceof Map) {
      rawList = parsed.zones ?: parsed.data ?: parsed.values().find { it instanceof List }
    } else if (parsed instanceof List) {
      rawList = parsed
    }

    if (!(rawList instanceof List)) {
      return [ok: false, error: "Unexpected JSON structure from /api/v1/zones (expected a list of zones)."]
    }

    def zones = []
    rawList.each { item ->
      if (!(item instanceof Map)) return
      def rawId = item.zone_id != null ? item.zone_id : (item.id != null ? item.id : item.zone)
      def zKey = normalizeZoneKey(rawId)
      if (!zKey || !zKey.isInteger()) return
      def zName = (item.name ?: item.description ?: "Zone ${zKey}").toString().trim()
      def zDesc = (item.description ?: zName).toString().trim()
      def zSerial = extractSerialFromText(zDesc) ?: extractSerialFromText(zName)
      zones << [
        id    : zKey.toInteger(),
        zone  : zKey,
        padded: zKey.padLeft(2, "0"),
        name  : zName,
        desc  : zDesc,
        serial: zSerial
      ]
    }
    zones = zones.sort { a, b -> a.id <=> b.id }
    return [ok: true, zones: zones]
  } catch (Exception e) {
    def safeMsg = e.message?.replace(apiKey.toString(), "****") ?: e.toString()
    log.warn "AlarmDecoder: Failed to fetch /api/v1/zones: ${safeMsg}"
    return [ok: false, error: "Could not reach /api/v1/zones: ${safeMsg}"]
  }
}

private void clearPendingSyncSettings() {
  def keysToRemove = settings?.keySet()?.findAll { it.startsWith("syncZoneType_") || it.startsWith("syncZoneDelete_") } ?: []
  keysToRemove.each { k ->
    try { app.removeSetting(k) } catch (Exception ignore) {}
  }
  state.remove("pendingSyncZones")
}

private Map getExistingZoneChildrenByNum() {
  def map = [:]
  getManagedChildDevices().each { dev ->
    if (!dev.deviceNetworkId.contains(":switch")) return
    def z = normalizeZoneKey(dev.getDataValue("zone"))
    if (z && z != "null") {
      map[z] = dev
    }
  }
  return map
}

def page_sync_zones(params) {
  def fetchError = null
  if (state.syncZonesNeedsFetch || state.pendingSyncZones == null) {
    state.syncZonesNeedsFetch = false
    def oldKeys = settings?.keySet()?.findAll { it.startsWith("syncZoneType_") || it.startsWith("syncZoneDelete_") } ?: []
    oldKeys.each { k ->
      try { app.removeSetting(k) } catch (Exception ignore) {}
    }
    def res = fetchZonesFromServer()
    if (res.ok) {
      state.pendingSyncZones = res.zones
    } else {
      state.pendingSyncZones = []
      fetchError = res.error
    }
  }

  def serverZones = state.pendingSyncZones ?: []
  def existingByNum = getExistingZoneChildrenByNum()
  def serverZoneNums = serverZones.collect { it.zone } as Set
  def orphanedZones = existingByNum.findAll { k, v -> !(k in serverZoneNums) }.sort { a, b ->
    (a.key.isInteger() && b.key.isInteger()) ? (a.key.toInteger() <=> b.key.toInteger()) : (a.key <=> b.key)
  }

  // Compute preview counts
  int toAdd = 0
  int toUpdate = 0
  int toSetSerial = 0
  int toChangeDriver = 0
  int unknownCount = 0
  int toDelete = 0

  serverZones.each { z ->
    def zNum = z.zone
    def existing = existingByNum[zNum]
    def existingType = existing ? driverNameToZoneType(existing.typeName) : null
    def inferred = existingType ?: inferZoneTypeStrict(z.name ?: z.desc)
    def chosen = settings?.containsKey("syncZoneType_${zNum}") ? settings["syncZoneType_${zNum}"] : inferred
    def newLabel = "${sname} Zone ${z.padded} - ${formatZoneName(z.name)}"
    if (!chosen) {
      unknownCount++
    } else if (chosen != "skip") {
      if (!existing) {
        toAdd++
      } else if (existingType != chosen) {
        toChangeDriver++
      } else {
        if (existing.label != newLabel) toUpdate++
        if (z.serial && existing.getDataValue("serial") != z.serial) toSetSerial++
      }
    }
  }
  orphanedZones.each { zNum, dev ->
    if (settings["syncZoneDelete_${zNum}"] == true) toDelete++
  }

  def typeOptions = getZoneTypeOptions()
  def returnPage = state.syncReturnPage ?: "page_main"
  def returnTitle = (returnPage == "page_setup_zones") ? "Cancel (Return to Setup Options)" : "Cancel (Return to Main)"

  return dynamicPage(name: "page_sync_zones", title: "Sync Zones from AlarmDecoder", install: false, uninstall: false) {
    section_no_save_note()
    if (fetchError) {
      section(secTitle("Error Fetching Zones")) {
        paragraph "<div style='background:#FDF2F2;border-left:4px solid #D9534F;padding:8px 10px;border-radius:3px;'>${fetchError}</div>"
        input(name: "RefetchSyncZones", type: "button", title: "Retry Fetch")
        href(name: "href_cancel_sync_zones", title: returnTitle, required: false, page: returnPage)
      }
      return
    }

    section("") {
      paragraph bannerHtml("Fetched <b>${serverZones.size()}</b> zone(s) from <b>${state.urn ?: 'AlarmDecoder'}</b> &nbsp;|&nbsp; Review below before applying")
      paragraph "<div style='background:#EEF5FC;border-left:4px solid #2C73B8;padding:6px 10px;border-radius:3px;font-size:12px;'>" +
                "<b>Pending:</b> +${toAdd} add &nbsp;|&nbsp; ~${toUpdate} rename &nbsp;|&nbsp; SN:${toSetSerial} &nbsp;|&nbsp; ⇄${toChangeDriver} driver change &nbsp;|&nbsp; -${toDelete} delete" +
                (unknownCount > 0 ? " &nbsp;|&nbsp; <span style='color:#D9534F;'><b>${unknownCount} unknown (select type)</b></span>" : "") +
                "<br/>Legend: <b>✓</b> = already exists &nbsp;|&nbsp; <b>✚</b> = new &nbsp;|&nbsp; <b>⚠</b> = unknown type (pick from dropdown). No changes are made until you tap <b>Apply Changes</b>.</div>"
    }

    section(secTitle("Server Zones (${serverZones.size()})")) {
      serverZones.each { z ->
        def zNum = z.zone
        def existing = existingByNum[zNum]
        def existingType = existing ? driverNameToZoneType(existing.typeName) : null
        def defaultType = existingType ?: inferZoneTypeStrict(z.name ?: z.desc)
        def niceName = formatZoneName(z.name)
        def rowTitle
        def snTag = z.serial ? " [SN: ${z.serial}]" : ""
        if (existing) {
          rowTitle = "✓ Zone ${z.padded} — ${niceName}${snTag} (exists: ${existing.label})"
        } else if (defaultType) {
          rowTitle = "✚ Zone ${z.padded} — ${niceName}${snTag} (new)"
        } else {
          rowTitle = "⚠ Zone ${z.padded} — ${niceName}${snTag} (new — select type)"
        }
        input(
          name: "syncZoneType_${zNum}",
          type: "enum",
          title: rowTitle,
          options: typeOptions,
          defaultValue: defaultType,
          required: false,
          submitOnChange: true
        )
      }
    }

    if (orphanedZones) {
      section(secTitle("Existing Zones Not on Server (${orphanedZones.size()})")) {
        paragraph "<span style='font-size:12px;color:#555;'>Check any zone below that you want deleted when applying changes.</span>"
        orphanedZones.each { zNum, dev ->
          input(
            name: "syncZoneDelete_${zNum}",
            type: "bool",
            title: "Delete ✓ Zone ${zNum.padLeft(2, '0')} — ${dev.label}",
            defaultValue: false,
            submitOnChange: true
          )
        }
      }
    }

    section(secTitle("Confirm or Cancel")) {
      href(
        name: "href_apply_sync_zones",
        title: "Apply Changes (+${toAdd} / ~${toUpdate} / SN:${toSetSerial} / ⇄${toChangeDriver} / -${toDelete})",
        required: false,
        description: "Create, rename, change driver, or delete child zone devices based on your selections above.",
        page: "page_sync_zones_apply"
      )
      input(name: "RefetchSyncZones", type: "button", title: "Re-fetch Zones from Server")
      href(
        name: "href_cancel_sync_zones",
        title: "Cancel (No Changes)",
        required: false,
        description: (returnPage == "page_setup_zones") ? "Return to setup options without modifying any child devices." : "Return to the main page without modifying any child devices.",
        page: returnPage
      )
    }
  }
}

def page_sync_zones_apply() {
  def serverZones = state.pendingSyncZones ?: []
  def existingByNum = getExistingZoneChildrenByNum()
  def serverZoneNums = serverZones.collect { it.zone } as Set

  def added = []
  def renamed = []
  def serialUpdated = []
  def driverChanged = []
  def deleted = []
  def skipped = []
  def errors = []

  serverZones.each { z ->
    def zNum = z.zone
    def existing = existingByNum[zNum]
    def existingType = existing ? driverNameToZoneType(existing.typeName) : null
    def defaultType = existingType ?: inferZoneTypeStrict(z.name ?: z.desc)
    def chosen = settings?.containsKey("syncZoneType_${zNum}") ? settings["syncZoneType_${zNum}"] : defaultType
    def label = "${sname} Zone ${z.padded} - ${formatZoneName(z.name)}"
    def dni = "${getChildKey()}:switch${zNum}"

    if (!chosen || chosen == "skip") {
      skipped << "Zone ${z.padded} (${formatZoneName(z.name)})"
      return
    }

    if (!existing) {
      def dev = createZoneChild(zNum, dni, chosen, label)
      if (dev) {
        if (z.serial) dev.updateDataValue("serial", z.serial)
        def snNote = z.serial ? ", SN: ${z.serial}" : ""
        added << "Zone ${z.padded} - ${formatZoneName(z.name)} (${getZoneTypeOptions()[chosen]}${snNote})"
      } else {
        errors << "Failed to create Zone ${z.padded}"
      }
    } else if (existingType != chosen) {
      // Preserve any custom data values before replacing driver
      def preserved = [:]
      ["serial", "zoneLoop", "tamperLoop", "invert"].each { key ->
        def val = existing.getDataValue(key)
        if (val != null && val != "null") preserved[key] = val
      }
      try {
        deleteManagedChildDevice(existing.deviceNetworkId)
        def dev = createZoneChild(zNum, dni, chosen, label)
        if (dev) {
          preserved.each { k, v -> dev.updateDataValue(k, v) }
          if (z.serial) dev.updateDataValue("serial", z.serial)
          driverChanged << "Zone ${z.padded} (${getZoneTypeOptions()[existingType] ?: existing.typeName} → ${getZoneTypeOptions()[chosen]})"
        } else {
          errors << "Failed to recreate Zone ${z.padded} with new driver"
        }
      } catch (Exception e) {
        errors << "Error changing driver on Zone ${z.padded}: ${e.message}"
      }
    } else {
      if (existing.label != label) {
        existing.setLabel(label)
        renamed << "Zone ${z.padded} → ${label}"
      }
      if (z.serial && existing.getDataValue("serial") != z.serial) {
        existing.updateDataValue("serial", z.serial)
        serialUpdated << "Zone ${z.padded} (${existing.label}) → SN: ${z.serial}"
      }
    }
  }

  existingByNum.each { zNum, dev ->
    if (zNum in serverZoneNums) return
    if (settings["syncZoneDelete_${zNum}"] == true) {
      try {
        def oldLabel = dev.label
        deleteManagedChildDevice(dev.deviceNetworkId)
        deleted << "Zone ${zNum.padLeft(2, '0')} (${oldLabel})"
      } catch (Exception e) {
        errors << "Error deleting Zone ${zNum.padLeft(2, '0')}: ${e.message}"
      }
    }
  }

  rebuildDeviceCaches()
  clearPendingSyncSettings()
  def returnPage = state.syncReturnPage ?: "page_main"
  def returnLabel = (returnPage == "page_setup_zones") ? "Return to Setup Options (Room, Switches, Pet Override, Notifications)" : "Return to Main Page"

  return dynamicPage(name: "page_sync_zones_apply", title: "Zone Sync Complete", install: true, uninstall: false) {
    section_no_save_note()
    section("") {
      paragraph bannerHtml("Added: <b>${added.size()}</b> &nbsp;|&nbsp; Renamed: <b>${renamed.size()}</b> &nbsp;|&nbsp; Serials: <b>${serialUpdated.size()}</b> &nbsp;|&nbsp; Driver Changed: <b>${driverChanged.size()}</b> &nbsp;|&nbsp; Deleted: <b>${deleted.size()}</b> &nbsp;|&nbsp; Skipped: <b>${skipped.size()}</b>")
      if (added) paragraph "<b>Added:</b><br/>" + added.join("<br/>")
      if (renamed) paragraph "<b>Renamed:</b><br/>" + renamed.join("<br/>")
      if (serialUpdated) paragraph "<b>Serials Updated:</b><br/>" + serialUpdated.join("<br/>")
      if (driverChanged) paragraph "<b>Driver Changed (recreated):</b><br/>" + driverChanged.join("<br/>")
      if (deleted) paragraph "<b>Deleted:</b><br/>" + deleted.join("<br/>")
      if (skipped) paragraph "<b>Skipped:</b><br/>" + skipped.join("<br/>")
      if (errors) paragraph "<div style='color:#D9534F;'><b>Errors:</b><br/>" + errors.join("<br/>") + "</div>"
      if (!added && !renamed && !serialUpdated && !driverChanged && !deleted && !errors) {
        paragraph "All zones are already in sync — no child devices were modified."
      }
    }
    section("") {
      href(name: "href_sync_done_home", title: returnLabel, required: false, page: returnPage)
    }
  }
}

private def createZoneChild(String zoneNum, String dni, String zoneType, String label) {
  if (NOCREATEDEV) return null
  def primary = getPrimaryDevice()
  if (!primary) {
    log.warn "createZoneChild: Primary device not found for ${label}"
    return null
  }
  def driverName = ZONE_DRIVER_MAP[zoneType] ?: ZONE_DRIVER_MAP["contact"]
  try {
    def existing = getManagedChildDevice(dni)
    if (existing) return existing

    def dev = primary.createChildDevice(
      driverName,
      dni,
      [
        name: dni,
        label: label,
        isComponent: false
      ]
    )
    dev.updateDataValue("zone", zoneNum)
    def initState = (settings?.defaultSensorToClosed == false) ? "on" : "off"
    _sendEventTranslate(dev, initState, false)
    applyDeviceUiDefaults(dev)
    if (settings?.infoOutput) {
      log.info "AlarmDecoder: Created zone ${zoneNum} (${zoneType}) -> ${label}"
    }
    return dev
  } catch (e) {
    log.error "There was an error (${e}) when trying to create zone ${zoneNum} (${label})"
    return null
  }
}

def sendNotification(notificationText) {
  if (settings?.debugOutput) logDebug "${notificationText}"
  notificationDevice?.each {
    it.deviceNotification("${notificationText}")
  }
}

def handlePanelAlarmStateChanged(String alarmType, boolean active, List faultedZones = []) {
  if (settings?.notifyOnAlarm == false) return
  def targets = settings?.alarmNotificationDevice ?: settings?.notificationDevice
  if (!targets) return

  long nowMs = now()
  String dedupeKey = "${alarmType}:${active}"
  def lastMap = atomicState.lastAlarmNotify ?: [:]
  Long lastTs = lastMap[dedupeKey] as Long
  if (lastTs && (nowMs - lastTs) < ALARM_NOTIFY_DEDUPE_MS) {
    if (settings?.debugOutput) {
      logDebug "handlePanelAlarmStateChanged: Suppressing duplicate '${dedupeKey}' alert (${nowMs - lastTs} ms since last)."
    }
    return
  }

  // If an active alarm arrives before the panel populates faulted zones, wait 2s
  // so a follow-up XML frame (or live faulted_zones read) can include the zone name.
  if (active && !faultedZones) {
    if (settings?.debugOutput) {
      logDebug "handlePanelAlarmStateChanged: Delaying '${alarmType}' alert 2s to capture faulted zone name(s)."
    }
    runIn(2, "flushPendingAlarmNotify", [data: [alarmType: alarmType], overwrite: true])
    return
  }

  sendPanelAlarmNotification(alarmType, active, faultedZones)
}

def flushPendingAlarmNotify(Map data) {
  String alarmType = data?.alarmType ?: "alarm"
  if (settings?.notifyOnAlarm == false) return
  def targets = settings?.alarmNotificationDevice ?: settings?.notificationDevice
  if (!targets) return

  long nowMs = now()
  String dedupeKey = "${alarmType}:true"
  def lastMap = atomicState.lastAlarmNotify ?: [:]
  Long lastTs = lastMap[dedupeKey] as Long
  if (lastTs && (nowMs - lastTs) < ALARM_NOTIFY_DEDUPE_MS) return

  def faultedZones = getPrimaryDevice()?.getStateValue("faulted_zones") ?: []
  sendPanelAlarmNotification(alarmType, true, faultedZones)
}

private void sendPanelAlarmNotification(String alarmType, boolean active, List faultedZones = []) {
  def targets = settings?.alarmNotificationDevice ?: settings?.notificationDevice
  if (!targets) return

  long nowMs = now()
  String dedupeKey = "${alarmType}:${active}"
  def lastMap = atomicState.lastAlarmNotify ?: [:]
  Long lastTs = lastMap[dedupeKey] as Long
  if (lastTs && (nowMs - lastTs) < ALARM_NOTIFY_DEDUPE_MS) return

  lastMap[dedupeKey] = nowMs
  atomicState.lastAlarmNotify = lastMap

  String zoneDesc = ""
  if (active && faultedZones) {
    if (state.zoneDeviceMap == null) rebuildDeviceCaches()
    def names = faultedZones.collect { z ->
      def zKey = normalizeZoneKey(z)
      def padded = zKey.padLeft(2, "0")
      def entries = state.zoneDeviceMap?.get(zKey)
      def labels = entries?.collect { getManagedChildDevice(it.dni)?.displayName }?.findAll { it }
      labels ? labels.join(", ") : "Zone ${padded}"
    }.findAll { it }.unique()
    if (names) {
      zoneDesc = " Faulted zones: ${names.join('; ')}."
    }
  }

  String msg
  if (alarmType == "fire") {
    msg = active ? "AlarmDecoder FIRE ALARM: Panel is in FIRE ALARM state!${zoneDesc}" : "AlarmDecoder: FIRE ALARM cleared."
  } else {
    msg = active ? "AlarmDecoder INTRUSION ALARM: Panel is ALARMING!${zoneDesc}" : "AlarmDecoder: Intrusion alarm cleared."
  }

  if (active) {
    log.warn msg
  } else if (settings?.infoOutput) {
    log.info msg
  }
  targets.each { dev ->
    dev.deviceNotification(msg)
  }
}

def handlePanelLowBattery(String zoneVal) {
  def zKey = normalizeZoneKey(zoneVal)
  if (!zKey) return
  if (settings?.notifyLowBattery == false || !notificationDevice) return

  def lowBatMap = state.rfxLowBatLastNotified ?: [:]
  String mapKey = "zone:${zKey}"
  long nowMs = now()
  Long lastSent = lowBatMap[mapKey] as Long
  if (lastSent && (nowMs - lastSent) < LOW_BAT_NOTIFY_COOLDOWN_MS) return

  lowBatMap[mapKey] = nowMs
  state.rfxLowBatLastNotified = lowBatMap

  def padded = zKey.padLeft(2, "0")
  def entries = state.zoneDeviceMap?.get(zKey)
  def labels = entries?.collect { getManagedChildDevice(it.dni)?.displayName }?.findAll { it }
  def zoneDesc = labels ? labels.join(', ') : "Zone ${padded}"
  def msg = "AlarmDecoder: Panel reports low battery on ${zoneDesc}. Please replace battery."
  log.warn msg
  sendNotification(msg)
}

private void recordRfxCorrelation(String sn, String zKey, String padded, String label) {
  if (!sn || !zKey) return
  if (state.serialDeviceMap?.containsKey(sn)) return

  def rfxMap = state.learnedRfxMap ?: [:]
  def entry = rfxMap[sn] ?: [candidates: [:]]
  String prevWinner = entry.zone?.toString()
  String notifiedZone = entry.notifiedZone?.toString()
  def candidates = (entry.candidates instanceof Map) ? entry.candidates : [:]
  int newCount = ((candidates[zKey] ?: 0) as Integer) + 1
  candidates[zKey] = newCount

  // Strict tie-breaking: keep previous winner unless a new zone strictly exceeds its count
  String winnerZone = prevWinner ?: zKey
  int winnerHits = (candidates[winnerZone] ?: 0) as Integer
  if (zKey != winnerZone && newCount > winnerHits) {
    winnerZone = zKey
    winnerHits = newCount
  }
  String winnerPadded = winnerZone.padLeft(2, "0")
  String winnerLabel = (winnerZone == zKey) ? label : (entry.label ?: "Zone ${winnerPadded}")

  boolean shouldNotifyNew = (!notifiedZone && winnerHits >= RFX_LEARN_MIN_HITS)
  boolean shouldNotifyUpdate = (notifiedZone && winnerZone != notifiedZone && winnerHits > ((candidates[notifiedZone] ?: 0) as Integer))
  String updatedNotifiedZone = (shouldNotifyNew || shouldNotifyUpdate) ? winnerZone : notifiedZone

  String ts = new Date().format("yyyy-MM-dd HH:mm:ss", location?.timeZone ?: TimeZone.getDefault())
  rfxMap[sn] = [
    zone        : winnerZone,
    padded      : winnerPadded,
    label       : winnerLabel,
    hits        : winnerHits,
    notifiedZone: updatedNotifiedZone,
    updated     : ts,
    candidates  : candidates
  ]
  state.learnedRfxMap = rfxMap
  getPrimaryDevice()?.setLearnedRfxMap(rfxMap)

  if (settings?.debugOutput) {
    logDebug "recordRfxCorrelation: SN ${sn} -> ${winnerLabel} (hits=${winnerHits}, candidates=${candidates})"
  }

  if (shouldNotifyNew) {
    def msg = "AlarmDecoder: Mapped new RFX sensor SN ${sn} -> ${winnerLabel} (Zone ${winnerPadded}, ${winnerHits}x)."
    if (settings?.infoOutput) log.info msg
    sendNotification(msg)
  } else if (shouldNotifyUpdate) {
    def msg = "AlarmDecoder: Updated RFX sensor SN ${sn} mapping -> ${winnerLabel} (Zone ${winnerPadded}, ${winnerHits}x vs Zone ${notifiedZone.padLeft(2, '0')})."
    if (settings?.infoOutput) log.info msg
    sendNotification(msg)
  }
}

private void updateZoneByNumber(zoneVal, stateStr, callerName) {
  def zKey = normalizeZoneKey(zoneVal)
  if (!zKey) return
  if (settings?.debugOutput) logDebug "${callerName}: zone=${zKey}"

  if (state.zoneDeviceMap == null) {
    rebuildDeviceCaches()
  }

  def entries = state.zoneDeviceMap?.get(zKey)
  if (stateStr == "on") {
    def padded = zKey.padLeft(2, "0")
    def labels = entries?.collect { getManagedChildDevice(it.dni)?.displayName }?.findAll { it }
    def label = labels ? labels.join(', ') : "Zone ${padded}"
    long faultNowMs = now()
    state.lastFaultedZone = [zone: zKey, padded: padded, label: label, ts: faultNowMs]
    def lrt = state.lastRfxTrip
    if (lrt?.ts && lrt?.sn) {
      long ageMs = faultNowMs - (lrt.ts as Long)
      if (ageMs >= 0 && ageMs <= RFX_CORRELATION_WINDOW_MS) {
        recordRfxCorrelation(lrt.sn, zKey, padded, label)
      }
    }
  }

  if (entries) {
    entries.each { entry ->
      def cd = getManagedChildDevice(entry.dni)
      if (cd) {
        _sendEventTranslate(cd, stateStr, false, entry.invert)
      }
    }
  } else {
    if (settings?.debugOutput) logDebug "${callerName}: Virtual device with zone #${zKey} not found."
    sendNotification("${callerName}: Virtual device with zone #${zKey} not found.")
  }
}

def monitorAlarmHandler(evt) {
  def syncMode = getHsmSyncMode()
  if (!(syncMode in ["bidirectional", "hsmToPanel"])) return
  if (state.lastMONStatus == evt.value) return

  if (settings?.debugOutput) {
    logDebug "monitorAlarmHandler -- update lastMONStatus to ${evt.value} from ${state.lastMONStatus}"
  }
  state.lastMONStatus = evt.value

  def device = getChildDevice(getDeviceKey())
  if (!device) return

  def armed = device.getStateValue("panel_armed")
  def armedStay = device.getStateValue("panel_armed_stay")
  def armedNight = device.getStateValue("panel_armed_night")

  if (evt.value == "armingAway") {
    if (!armed && !armedStay && !armedNight) device.arm_away()
  } else if (evt.value == "armedHome") {
    if (!armed && !armedStay && !armedNight) device.arm_stay()
  } else if (evt.value == "armedNight") {
    if (!armed && !armedStay && !armedNight) device.arm_night()
  } else if (evt.value == "disarmed" || evt.value == "allDisarmed") {
    if (armed || armedStay || armedNight) device.disarm()
  }
}

def initSubscriptions() {
  if (settings?.debugOutput) logDebug "initSubscriptions: Subscribe to handlers"
  subscribe(location, "hsmStatus", monitorAlarmHandler)
  subscribe(location, null, locationHandler, [filterEvents: false])
}

def discover_alarmdecoder() {
  if (settings?.debugOutput) logDebug "discover_alarmdecoder"
  sendHubCommand(getHubAction("lan discovery ${SSDPTERM}"))
}

def sendVerify(DNI, ssdpPath) {
  String ip = getHostAddressFromDNI(DNI)
  if (settings?.debugOutput) logDebug "verifyAlarmDecoder: ${DNI} ssdpPath: ${ssdpPath} ip: ${ip}"
  sendHubCommand(getHubAction([method: "GET", path: ssdpPath, headers: [Host: ip, Accept: "*/*"]], DNI))
}

def refresh_alarmdecoders() {
  if (settings?.debugOutput) logDebug "refresh_alarmdecoders"
  def device = getChildDevice(getDeviceKey())
  if (device) {
    if (device._get_api_key()) {
      device.refresh()
    } else {
      log.error "refresh_alarmdecoders no API KEY for: ${device} @ ${device.getDataValue("urn")}"
    }
  }
}

def getDevices() {
  if (!state.devices) {
    state.devices = [:]
  }
  return state.devices
}

def addExistingDevices() {
  if (settings?.debugOutput) logDebug "addExistingDevices: ${input_selected_devices}"

  def selected_devices = (input_selected_devices instanceof String) ? [input_selected_devices] : input_selected_devices
  selected_devices.each { dni ->
    def ipHex = dni.contains(":") ? dni.split(":")[0] : dni
    def rootKey = getDeviceKey(ipHex, null)
    def d = getChildDevice(rootKey)
    if (!d) {
      def newDevice = getDevices().find { k, v -> "${v.ip}:${v.port}" == dni }
      if (newDevice) {
        state.ip = newDevice.value.ip
        state.port = newDevice.value.port
        state.hubId = newDevice.value.hubId
        state.primaryMac = newDevice.value.mac
        state.urn = convertHexToIP(state.ip) + ":" + convertHexToInt(state.port)

        try {
          d = addChildDevice(
            APPNAMESPACE,
            "AlarmDecoder network appliance",
            "${getDeviceKey()}",
            state.hubId,
            [
              name: "${getDeviceKey()}",
              label: "${guiname}",
              completedSetup: true,
              data: [
                mac: newDevice.value.mac,
                ssdpUSN: newDevice.value.ssdpUSN,
                urn: state.urn,
                ssdpPath: newDevice.value.ssdpPath
              ]
            ]
          )
          d.sendEvent(name: "panel_state", value: "notready")
          applyDeviceUiDefaults(d)
        } catch (e) {
          log.error "Error creating root device ${guiname}: ${e}"
        }
      }
    }

  }
}

def parseEventMessage(String message, String expectedMac = null) {
  def event = [:]
  try {
    def headersRaw = null
    def bodyRaw = null
    def parts = message.split(',')

    for (int i = 0; i < parts.size(); i++) {
      def part = parts[i].trim()
      if (part.startsWith('devicetype:')) {
        event.devicetype = part.substring(11).trim()
      } else if (part.startsWith('mac:')) {
        def val = part.substring(4).trim()
        if (val) event.mac = val
      } else if (part.startsWith('requestId:')) {
        def val = part.substring(10).trim()
        if (val) event.requestId = val
      } else if (part.startsWith('ip:')) {
        def val = part.substring(3).trim()
        if (val) event.ip = val
      } else if (part.startsWith('port:')) {
        def val = part.substring(5).trim()
        if (val) event.port = val
      } else if (part.startsWith('networkAddress:')) {
        def val = part.substring(15).trim()
        if (val) event.ip = val
      } else if (part.startsWith('deviceAddress:')) {
        def val = part.substring(14).trim()
        if (val) event.port = val
      } else if (part.startsWith('ssdpPath:')) {
        def val = part.substring(9).trim()
        if (val) event.ssdpPath = val
      } else if (part.startsWith('ssdpUSN:')) {
        def val = part.substring(8).trim()
        if (val) event.ssdpUSN = val
      } else if (part.startsWith('ssdpTerm:')) {
        def val = part.substring(9).trim()
        if (val) event.ssdpTerm = val
      } else if (part.startsWith('headers:')) {
        headersRaw = part.substring(8).trim()
      } else if (part.startsWith('body:')) {
        bodyRaw = part.substring(5).trim()
      }
    }

    // Skip Base64 decoding and regex if MAC doesn't match and this isn't an AlarmDecoder SSDP packet
    boolean isSsdp = event.ssdpTerm?.contains(SSDPTERM)
    if (expectedMac && !isSsdp && event.mac != expectedMac) {
      return [skipped: true]
    }

    if (headersRaw) {
      event.headers = new String(headersRaw.decodeBase64())
      def m = (event.headers =~ "Content-Type:.*")
      event.contenttype = m ? m[0] : null
    }
    if (bodyRaw) {
      event.body = new String(bodyRaw.decodeBase64())
    }
  } catch (Exception e) {
    log.error "exception ${e} in parseEventMessage"
  }
  return event
}

def verifyAlarmDecoders() {
  def devices = getDevices().findAll { it?.value?.verified != true }
  devices.each {
    if (it?.value?.ssdpPath?.contains("xml")) {
      sendVerify("${it.value.ip}:${it.value.port}", it.value.ssdpPath)
    }
  }
}

def verifyAlarmDecoder(String DNI, String ssdpPath) {
  sendVerify(DNI, ssdpPath)
}

private String convertHexToIP(hex) {
  return [
    convertHexToInt(hex[0..1]),
    convertHexToInt(hex[2..3]),
    convertHexToInt(hex[4..5]),
    convertHexToInt(hex[6..7])
  ].join(".")
}

private Integer convertHexToInt(hex) {
  return Integer.parseInt(hex, 16)
}

private String getDeviceKey() {
  return "${state.ip}"
}

private String getDeviceKey(ip, port) {
  return "${ip}"
}

private String getChildKey() {
  return "AD-${app.id}-${state.ip}"
}

private def getPrimaryDevice() {
  return state.ip ? getChildDevice(getDeviceKey()) : null
}

private def getManagedChildDevices() {
  def primary = getPrimaryDevice()
  return primary ? (primary.getAllZoneChildDevices() ?: []) : []
}

private def getManagedChildDevice(String dni) {
  def primary = getPrimaryDevice()
  return primary ? primary.getZoneChildDevice(dni) : null
}

private void deleteManagedChildDevice(String dni) {
  def primary = getPrimaryDevice()
  if (primary) {
    primary.deleteZoneChildDevice(dni)
  }
}

private String getHubURN() {
  def hub = location.hubs[0]
  return "${hub.getDataValue("localIP")}:${hub.getDataValue("localSrvPortTCP")}"
}

private getHostAddressFromDNI(d) {
  if (d) {
    def parts = d.split(":")
    if (parts.size() == 2) {
      return "${convertHexToIP(parts[0])}:${convertHexToInt(parts[1])}"
    }
  }
  return ""
}

private getDeviceNamePart(d) {
  return d.deviceNetworkId.split(":")[1].trim()
}

def _sendEventTranslate(ad2d, stateVal, stateChange = false, Boolean invertOverride = null) {
  boolean invert = (invertOverride != null) ? invertOverride : (ad2d.getDataValue("invert") == "true")
  boolean active = (stateVal == "on")
  if (invert) active = !active

  if (ad2d.hasCapability("Switch")) {
    ad2d.sendEvent(name: "switch", value: (active ? "on" : "off"), isStateChange: stateChange)
  }
  if (ad2d.hasCapability("Contact Sensor")) {
    ad2d.sendEvent(name: "contact", value: (active ? "open" : "closed"), isStateChange: stateChange)
  }
  if (ad2d.hasCapability("Motion Sensor")) {
    ad2d.sendEvent(name: "motion", value: (active ? "active" : "inactive"), isStateChange: stateChange)
  }
  if (ad2d.hasCapability("Shock Sensor")) {
    ad2d.sendEvent(name: "shock", value: (active ? "detected" : "clear"), isStateChange: stateChange)
  }
  if (ad2d.hasCapability("Carbon Monoxide Detector")) {
    ad2d.sendEvent(name: "carbonMonoxide", value: (active ? "detected" : "clear"), isStateChange: stateChange)
  }
  if (ad2d.hasCapability("Smoke Detector")) {
    ad2d.sendEvent(name: "smoke", value: (active ? "detected" : "clear"), isStateChange: stateChange)
  }
}

/*** Hubitat Local UI Helpers (Default Current State & Room Assignment) ***/

private String getLocalHubBaseUrl() {
  def ip = location.hubs[0]?.getDataValue("localIP")
  return "http://${ip}:8080"
}

private Map fetchHubRooms() {
  def rooms = [:]
  try {
    httpGet([uri: "${getLocalHubBaseUrl()}/room/listRoomsJson", contentType: "application/json", timeout: 5]) { resp ->
      if (resp?.status == 200 && resp?.data instanceof List) {
        resp.data.findAll { it?.id != null && it?.name }
          .sort { a, b -> a.name.toString().toLowerCase() <=> b.name.toString().toLowerCase() }
          .each { r -> rooms[r.id.toString()] = r.name.toString() }
      }
    }
  } catch (Exception e) {
    log.warn "AlarmDecoder: Could not load hub rooms (/room/listRoomsJson): ${e.message}"
  }
  return rooms
}

private void applyDefaultCurrentState(def dev) {
  if (!dev?.id) return
  def targetState = DEFAULT_CURRENT_STATES[dev.typeName]
  if (!targetState) return
  try {
    def currentDef = dev.hasProperty("defaultCurrentState") ? (dev.defaultCurrentState ?: "").toString().trim() : ""
    if (currentDef == targetState) return
    def url = "${getLocalHubBaseUrl()}/device/setDefaultCurrentState?id=${dev.id}&currentState=${URLEncoder.encode(targetState, 'UTF-8')}"
    httpGet([uri: url, timeout: 5]) { resp ->
      if (resp?.status == 200) {
        if (settings?.debugOutput) logDebug "applyDefaultCurrentState: ${dev.label} (#${dev.id}) -> ${targetState}"
      } else {
        log.warn "AlarmDecoder: setDefaultCurrentState returned HTTP ${resp?.status} for ${dev.label} (#${dev.id})"
      }
    }
  } catch (Exception e) {
    log.warn "AlarmDecoder: Could not set defaultCurrentState on ${dev.label} (#${dev.id}): ${e.message}"
  }
}

private void applyRoomAssignment(def dev, String roomIdStr) {
  if (!dev?.id || !roomIdStr || !roomIdStr.isInteger()) return
  int targetRoomId = roomIdStr.toInteger()
  try {
    def fullJson = null
    httpGet([uri: "${getLocalHubBaseUrl()}/device/fullJson/${dev.id}", contentType: "application/json", timeout: 5]) { resp ->
      if (resp?.status == 200) fullJson = resp.data
    }
    if (!(fullJson instanceof Map) || !(fullJson.device instanceof Map)) return
    def dv = fullJson.device
    def existingRoomId = (dv.roomId != null) ? dv.roomId.toString().toInteger() : 0
    if (existingRoomId == targetRoomId) return

    def keepDefState = (DEFAULT_CURRENT_STATES[dev.typeName] ?: dv.defaultCurrentState ?: "").toString().trim()
    def dashIds = (fullJson.dashboards instanceof List)
      ? fullJson.dashboards.findAll { it?.selected }.collect { it.id }
      : []

    def formBody = new LinkedHashMap([
      name                  : dv.name,
      label                 : dv.label,
      zigbeeId              : dv.zigbeeId,
      maxEvents             : dv.maxEvents,
      maxStates             : dv.maxStates,
      spammyThreshold       : dv.spammyThreshold,
      deviceNetworkId       : dv.deviceNetworkId,
      deviceTypeId          : dv.deviceTypeId,
      deviceTypeReadableType: dv.deviceTypeReadableType,
      roomId                : targetRoomId,
      defaultCurrentState   : keepDefState,
      showOnHome            : (dv.showOnHome != false),
      meshEnabled           : dv.meshEnabled,
      retryEnabled          : dv.retryEnabled,
      meshFullSync          : dv.meshFullSync,
      homeKitEnabled        : fullJson.homeKitEnabled,
      locationId            : dv.locationId,
      hubId                 : dv.hubId,
      groupId               : dv.groupId,
      dashboardIds          : dashIds,
      tags                  : dv.tags,
      defaultIcon           : (dv.defaultIcon ?: dv.icon),
      notes                 : (dv.notes ?: ""),
      id                    : dv.id,
      version               : dv.version,
      controllerType        : dv.controllerType
    ])

    def encodedParts = []
    formBody.each { k, v ->
      def ek = URLEncoder.encode(k.toString(), "UTF-8")
      if (v == true) {
        encodedParts << "${ek}=on"
      } else if (v instanceof List) {
        v.each { item ->
          def ev = URLEncoder.encode(item != null ? item.toString() : "", "UTF-8")
          encodedParts << "${ek}=${ev}"
        }
      } else if (v != false) {
        def ev = URLEncoder.encode(v != null ? v.toString() : "", "UTF-8")
        encodedParts << "${ek}=${ev}"
      }
    }

    httpPost([
      uri               : "${getLocalHubBaseUrl()}/device/update",
      requestContentType: "application/x-www-form-urlencoded",
      body              : encodedParts.join("&"),
      timeout           : 5
    ]) { resp ->
      if (resp?.status == 200) {
        if (settings?.debugOutput) logDebug "applyRoomAssignment: ${dev.label} (#${dev.id}) -> roomId=${targetRoomId}"
      } else {
        log.warn "AlarmDecoder: Room update returned HTTP ${resp?.status} for ${dev.label} (#${dev.id})"
      }
    }
  } catch (Exception e) {
    log.warn "AlarmDecoder: Could not assign room on ${dev.label} (#${dev.id}): ${e.message}"
  }
}

private void applyDeviceUiDefaults(def dev) {
  if (!dev) return
  applyDefaultCurrentState(dev)
  if (settings?.deviceRoomId) {
    applyRoomAssignment(dev, settings.deviceRoomId.toString())
  }
}

private void applyDefaultsToAllDevices() {
  def primary = getPrimaryDevice()
  if (primary) applyDeviceUiDefaults(primary)
  getManagedChildDevices()?.each { dev ->
    applyDeviceUiDefaults(dev)
  }
}

def logInfo(msg) {
  if (settings?.infoOutput) log.info msg
}

def logDebug(msg) {
  if (settings?.debugOutput) log.debug msg
}

def logTrace(msg) {
  if (settings?.traceOutput) log.trace msg
}
