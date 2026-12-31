/**
 *  AlarmDecoder Network Appliance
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
 *    - Added state-aware duplicate command suppression and 5-second
 *      same-command dedupe on disarm/arm_away/arm_stay/arm_night/arm_instant.
 *
 *  v1.0.0 - 2026-12-30 - Kurt Sanders
 *    - Initial release of AlarmDecoder Pro network appliance driver.
 *    - Unified panel status/control, faultedZones/faultedZoneCount/bypass(zone),
 *      color-coded displayStatus HTML badge, accurate NIGHT-STAY detection,
 *      asynchttpGet refresh(), secret redaction in trace logs, and device-owned
 *      child helpers.
 */

import groovy.json.JsonSlurper
import groovy.transform.Field

@Field static final String APPNAMESPACE = "kurtsanders"
@Field static final String VERSION = "1.0.1"
@Field static final long COMMAND_DEDUPE_MS = 5000L // Suppress identical duplicate arm/disarm commands within 5s

preferences {
  section() {
    input(
      name: "api_key",
      type: "password",
      title: "API Key",
      description: "The key to access the REST API",
      required: true)
    input(
      name: "user_code",
      type: "password",
      title: "Alarm Code",
      description: "The user code for the panel",
      required: true)
    input(
      name: "panel_type",
      type: "enum",
      title: "Panel Type",
      description: "Type of panel [ADEMCO,DSC]",
      options: ["ADEMCO", "DSC"],
      defaultValue: "ADEMCO",
      required: true)
    input(name: "infoOutput", type: "bool", title: "Enable Info logging", defaultValue: false)
    input(name: "debugOutput", type: "bool", title: "Enable Debug logging", defaultValue: false)
    input(name: "traceOutput", type: "bool", title: "Enable Trace logging", defaultValue: false)
  }
}

metadata {
  definition(
    name: "AlarmDecoder network appliance",
    namespace: "kurtsanders",
    author: "Kurt Sanders") {

    capability "Refresh"
    capability "Actuator"

    attribute(
      "panel_state",
      "enum",
      [
        "armed",
        "armed_exit",
        "armed_stay",
        "armed_stay_exit",
        "armed_night",
        "armed_night_exit",
        "disarmed",
        "alarming",
        "fire",
        "ready",
        "notready"
      ]
    )
    attribute "armed", "enum", ["armed", "disarmed"]
    attribute "alarmStatus", "enum", ["off", "stay", "away", "night"]
    attribute "ready", "enum", ["on", "off"]
    attribute "bypassed", "enum", ["on", "off"]
    attribute "chime", "enum", ["on", "off"]
    attribute "exit", "enum", ["on", "off"]
    attribute "perimeterOnly", "enum", ["on", "off"]
    attribute "entryDelayOff", "enum", ["on", "off"]
    attribute "fireDetected", "enum", ["detected", "clear"]
    attribute "alarming", "enum", ["on", "off"]
    attribute "onBattery", "enum", ["true", "false"]
    attribute "powered", "enum", ["true", "false"]
    attribute "panic_state", "string"
    attribute "fire_state", "string"
    attribute "aux_state", "string"
    attribute "faultedZones", "string"
    attribute "faultedZoneCount", "number"
    attribute "displayStatus", "string"

    command "disarm"
    command "arm_stay"
    command "exit"
    command "arm_away"
    command "arm_night"
    command "arm_instant"
    command "fire"
    command "fire1"
    command "fire2"
    command "panic"
    command "panic1"
    command "panic2"
    command "aux"
    command "aux1"
    command "aux2"
    command "chime"
    command "bypass", [[name: "zone*", type: "NUMBER", description: "Zone number to bypass"]]
    command "bypassFaultedZones"
  }
}

/*** Event Handlers ***/

def installed() {
  sendEvent(name: "faultedZones", value: "none")
  sendEvent(name: "faultedZoneCount", value: 0)
  sendEvent(name: "displayStatus", value: formatDisplayStatus(device.currentValue("panel_state") ?: "notready"))
  parent?.rebuildDeviceCaches()
}

def uninstalled() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- handler.uninstalled"
}

def updated() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- handler.updated"

  state.faulted_zones = []

  // Raw panel state values
  state.panel_ready = true
  state.panel_armed = false
  state.panel_armed_stay = false
  state.panel_armed_night = false
  state.panel_exit = false
  state.panel_bypassed = false
  state.panel_fire_detected = false
  state.panel_alarming = false
  state.panel_panicked = false
  state.panel_on_battery = false
  state.panel_powered = true
  state.panel_chime = false
  state.panel_perimeter_only = false
  state.panel_entry_delay_off = false

  // Calculated alarm state ENUM
  state.panel_state = "disarmed"
  state.alarm_status = "off"
  state.armed = false

  // Internal state vars
  state.panic_started = null
  state.fire_started = null
  state.aux_started = null

  if (device.currentValue("faultedZones") != "none") {
    sendEvent(name: "faultedZones", value: "none")
  }
  if (device.currentValue("faultedZoneCount") != 0) {
    sendEvent(name: "faultedZoneCount", value: 0)
  }

  parent?.rebuildDeviceCaches()

  unschedule()
  subscribeNotifications()
  if (settings?.infoOutput) runIn(1800, "infoOff", [overwrite: true])
  if (settings?.debugOutput) runIn(1800, "debugOff", [overwrite: true])
  if (settings?.traceOutput) runIn(1800, "traceOff", [overwrite: true])

  // UPnP TIMEOUT is Second-28800 (8 hours); renew every 3 hours instead of every 5 minutes
  runEvery3Hours(subscribeNotifications)
}

def parse(String description) {
  def events = []
  def em = parent.parseEventMessage(description, getDataValue("mac"))

  if (!em || em.skipped) {
    return events
  }

  if (em.mac != getDataValue("mac")) {
    if ((settings?.debugOutput || parent?.debugOutput)) {
      log.debug "--- parse: skipping event incorrect mac address: ${em.mac}"
    }
    return events
  }

  if (!em.headers) {
    if ((settings?.debugOutput || parent?.debugOutput)) {
      log.debug "--- parse: skipping event missing headers from ${em.mac}"
    }
    return events
  }

  def bodyString = em.body ?: ""
  if (!bodyString) {
    return events
  }

  if ((settings?.traceOutput || parent?.traceOutput)) {
    def rID = (em.requestId?.length() > 12) ? em.requestId.substring(em.requestId.length() - 12) : "000000000000"
    logTrace "--- parse: mac: ${em.mac} requestId: ${rID}"
  }

  if ((settings?.debugOutput || parent?.debugOutput)) {
    logDebug "--- parse: type: ${em.contenttype} rid: ${em.requestId} bodyLen: ${bodyString.length()}"
  }

  def type = em.contenttype
  if (type?.contains("json")) {
    events.addAll(parse_json(bodyString))
  } else if (type?.contains("xml")) {
    events.addAll(parse_xml(bodyString))
  } else if ((settings?.debugOutput || parent?.debugOutput)) {
    logDebug "--- parse: unknown type: ${type}"
  }

  if ((settings?.debugOutput || parent?.debugOutput) && events) {
    logDebug "--- parse: events: ${events}"
  }

  return events
}

/*** Capabilities ***/

def refresh() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- handler.refresh"
  def urn = getDataValue("urn")
  def apikey = _get_api_key()
  if (!urn || !apikey) {
    log.warn "--- refresh: missing urn or api_key"
    return
  }
  def params = [
    uri        : "http://${urn}/api/v1/alarmdecoder?apikey=${apikey}",
    contentType: "application/json",
    timeout    : 10
  ]
  asynchttpGet("refreshCallback", params)
}

def refreshCallback(resp, data) {
  if (resp?.hasError()) {
    log.warn "--- refreshCallback: HTTP ${resp.getStatus()} - ${resp.getErrorMessage()}"
    return
  }
  def body = resp?.getData()
  if (!body) {
    if ((settings?.debugOutput || parent?.debugOutput)) logDebug "--- refreshCallback: empty body"
    return
  }
  if ((settings?.debugOutput || parent?.debugOutput)) {
    logDebug "--- refreshCallback: bodyLen=${body.length()}"
  }
  def events = parse_json(body)
  if ((settings?.debugOutput || parent?.debugOutput) && events) {
    logDebug "--- refreshCallback: events: ${events}"
  }
  events?.each { evt -> sendEvent(evt) }
}

/*** Commands ***/

private boolean shouldSkipDuplicateCommand(String cmdName) {
  long nowMs = now()
  if (state.lastCmd == cmdName && state.lastCmdTs != null) {
    long ageMs = nowMs - (state.lastCmdTs as Long)
    if (ageMs >= 0 && ageMs < COMMAND_DEDUPE_MS) {
      if ((settings?.debugOutput || parent?.debugOutput)) {
        logDebug "--- ${cmdName}: duplicate command sent ${ageMs}ms ago, skipping."
      }
      return true
    }
  }
  state.lastCmd = cmdName
  state.lastCmdTs = nowMs
  return false
}

def disarm() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- disarm"
  if (state.armed == false && !state.panel_alarming && !state.panel_fire_detected) {
    if ((settings?.debugOutput || parent?.debugOutput)) {
      logDebug "--- disarm: panel already disarmed, skipping duplicate command."
    }
    return null
  }
  if (shouldSkipDuplicateCommand("disarm")) return null
  def user_code = _get_user_code()
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}1"
  } else if (settings.panel_type == "DSC") {
    keys = "${user_code}"
  } else {
    log.warn "--- disarm: unknown panel_type."
  }
  return send_keys(keys)
}

def exit() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- exit"
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "*"
  } else if (settings.panel_type == "DSC") {
    keys = "S8"
  } else {
    log.warn "--- exit: unknown panel_type."
  }
  return send_keys(keys)
}

def arm_away() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- arm_away"
  Boolean overrideBool = parent?.checkPetSafetySwitch()
  if (overrideBool) {
    log.info "AlarmDecoder: Pet Safety Switch is ON. Changing 'armAway' to 'armStay' for pet safety."
    return arm_stay()
  }
  if (state.armed == true && state.alarm_status == "away") {
    if ((settings?.debugOutput || parent?.debugOutput)) {
      logDebug "--- arm_away: panel already armed away, skipping duplicate command."
    }
    return null
  }
  if (shouldSkipDuplicateCommand("arm_away")) return null
  def user_code = _get_user_code()
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}2"
  } else if (settings.panel_type == "DSC") {
    keys = "<S5>"
  } else {
    log.warn "--- arm_away: unknown panel_type."
  }
  return send_keys(keys)
}

def arm_stay() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- arm_stay"
  if (state.armed == true && state.alarm_status == "stay") {
    if ((settings?.debugOutput || parent?.debugOutput)) {
      logDebug "--- arm_stay: panel already armed stay, skipping duplicate command."
    }
    return null
  }
  if (shouldSkipDuplicateCommand("arm_stay")) return null
  def user_code = _get_user_code()
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}3"
  } else if (settings.panel_type == "DSC") {
    keys = "<S4>"
  } else {
    log.warn "--- arm_stay: unknown panel_type."
  }
  return send_keys(keys)
}

def arm_night() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- arm_night"
  if (state.armed == true && state.alarm_status == "night") {
    if ((settings?.debugOutput || parent?.debugOutput)) {
      logDebug "--- arm_night: panel already armed night, skipping duplicate command."
    }
    return null
  }
  if (shouldSkipDuplicateCommand("arm_night")) return null
  def user_code = _get_user_code()
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}33"
  } else if (settings.panel_type == "DSC") {
    keys = "<S4>*1"
  } else {
    log.warn "--- arm_night: unknown panel_type."
  }
  return send_keys(keys)
}

def arm_instant() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- arm_instant"
  if (shouldSkipDuplicateCommand("arm_instant")) return null
  def user_code = _get_user_code()
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}7"
  } else if (settings.panel_type == "DSC") {
    keys = "<S4>*9"
  } else {
    log.warn "--- arm_instant: unknown panel_type."
  }
  return send_keys(keys)
}

def fire() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- fire"
  state.fire_started = null
  return send_keys("<S1>")
}

def fire1() {
  state.fire_started = now()
  runIn(10, checkFire)
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "Fire stage 1: ${state.fire_started}"
}

def fire2() {
  state.fire_started = now()
  runIn(10, checkFire)
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "Fire stage 2: ${state.fire_started}"
}

def checkFire() {
  if (state.fire_started != null && (now() - state.fire_started) >= 5000) {
    sendEvent(name: "fire_state", value: "default")
    if ((settings?.traceOutput || parent?.traceOutput)) logTrace "clearing fire"
  }
}

def panic() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- panic"
  state.panic_started = null
  return send_keys("<S2>")
}

def panic1() {
  state.panic_started = now()
  runIn(10, checkPanic)
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "Panic stage 1: ${state.panic_started}"
}

def panic2() {
  state.panic_started = now()
  runIn(10, checkPanic)
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "Panic stage 2: ${state.panic_started}"
}

def checkPanic() {
  if (state.panic_started != null && (now() - state.panic_started) >= 5000) {
    sendEvent(name: "panic_state", value: "default")
    if ((settings?.traceOutput || parent?.traceOutput)) logTrace "clearing panic"
  }
}

def aux() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- aux"
  state.aux_started = null
  return send_keys("<S3>")
}

def aux1() {
  state.aux_started = now()
  runIn(10, checkAux)
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "Aux stage 1: ${state.aux_started}"
}

def aux2() {
  state.aux_started = now()
  runIn(10, checkAux)
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "Aux stage 2: ${state.aux_started}"
}

def checkAux() {
  if (state.aux_started != null && (now() - state.aux_started) >= 5000) {
    sendEvent(name: "aux_state", value: "default")
    if ((settings?.traceOutput || parent?.traceOutput)) logTrace "clearing aux"
  }
}

def bypass(zone) {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- bypass ${zone}"
  def zoneStr = zone?.toString()?.trim()
  if (!zoneStr || !zoneStr.isInteger() || zoneStr.toInteger() == 0) {
    return
  }

  def user_code = _get_user_code()
  def padded = zoneStr.padLeft(2, "0")
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}6${padded}*"
  } else if (settings.panel_type == "DSC") {
    keys = "*1${padded}#"
  } else {
    log.warn "--- bypass: unknown panel_type."
  }
  return send_keys(keys)
}

def bypassFaultedZones() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- bypassFaultedZones"
  def zones = (state.faulted_zones instanceof Collection) ? state.faulted_zones.findAll { it?.toString()?.trim()?.isInteger() && it.toString().trim().toInteger() > 0 }.unique() : []
  if (!zones) {
    if ((settings?.infoOutput || parent?.infoOutput)) logInfo "AlarmDecoder: No faulted zones to bypass."
    return null
  }
  if ((settings?.infoOutput || parent?.infoOutput)) logInfo "AlarmDecoder: Bypassing faulted zone(s): ${zones.join(', ')}"
  def lastResp = null
  zones.eachWithIndex { z, idx ->
    if (idx > 0) pauseExecution(350)
    lastResp = bypass(z)
  }
  return lastResp
}

def chime() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- chime"
  def user_code = _get_user_code()
  def keys = ""
  if (settings.panel_type == "ADEMCO") {
    keys = "${user_code}9*"
  } else if (settings.panel_type == "DSC") {
    keys = "<S6>"
  } else {
    log.warn "--- chime: unknown panel_type."
  }
  return send_keys(keys)
}

/*** Business Logic ***/

def update_state(data) {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- update_state"
  def events = []
  def eventId = data.eventid

  // Transient event-only frames: invoke parent directly to avoid DB event bounce
  if (eventId == 14) {
    parent?.handleCidEvent(data.rawmessage)
    return events
  }
  if (eventId == 17) {
    parent?.handleRfxEvent(data.eventmessage)
    return events
  }
  if (eventId == 18 || eventId == 19) {
    // EXP / AUI frames are not mapped to Hubitat devices
    return events
  }

  checkLowBatteryMessage(data.last_message_received ?: data.eventmessage)

  // Event Type 5: Bypass (deduplicated against state)
  if (eventId == 5) {
    def bypassed = data.panel_bypassed ? true : false
    if (bypassed != state.panel_bypassed) {
      state.panel_bypassed = bypassed
      events << createEvent(name: "bypassed", value: (bypassed ? "on" : "off"))
    }
    return events
  }

  // Event Type 16: Chime (deduplicated against state)
  if (eventId == 16) {
    def chimeOn = data.panel_chime ? true : false
    if (chimeOn != state.panel_chime) {
      state.panel_chime = chimeOn
      def chimeVal = chimeOn ? "on" : "off"
      events << createEvent(name: "chime", value: chimeVal)
      parent?.syncActionButtonState("chimeMode", chimeVal)
    }
    return events
  }

  // Full panel state evaluation
  def armed = (data.panel_armed || data.panel_armed_stay == true) ? true : false
  def panel_state = data.panel_ready ? "ready" : "notready"

  if (data.panel_ready != state.panel_ready) {
    events << createEvent(name: "ready", value: (data.panel_ready ? "on" : "off"))
  }

  // Distinguish NIGHT-STAY from regular STAY using the panel display/flag rather than perimeter_only
  def lastMsg = (data.last_message_received ?: data.eventmessage)?.toString()?.toUpperCase() ?: ""
  boolean isNight = (data.panel_armed_stay == true) && (lastMsg.contains("NIGHT") || data.panel_armed_night == true)

  if (armed) {
    if (data.panel_exit) {
      if (data.panel_armed_stay) {
        panel_state = isNight ? "armed_night_exit" : "armed_stay_exit"
      } else {
        panel_state = "armed_exit"
      }
    } else if (data.panel_armed_stay) {
      panel_state = isNight ? "armed_night" : "armed_stay"
    } else {
      panel_state = "armed"
    }
  }

  if (data.panel_alarming) {
    panel_state = "alarming"
  }
  if (data.panel_fire_detected) {
    panel_state = "fire"
  }

  def currentFaultList = (data.panel_zones_faulted != null) ? data.panel_zones_faulted : (state.faulted_zones ?: [])

  if (data.panel_fire_detected != state.panel_fire_detected) {
    events << createEvent(name: "fireDetected", value: (data.panel_fire_detected ? "detected" : "clear"))
    parent?.syncActionButtonState("alarmFire", (data.panel_fire_detected ? "on" : "off"))
    parent?.handlePanelAlarmStateChanged("fire", (data.panel_fire_detected ? true : false), currentFaultList)
  }

  if (armed != state.armed) {
    events << createEvent(name: "armed", value: (armed ? "armed" : "disarmed"))
    parent?.syncActionButtonState("disarm", (armed ? "on" : "off"))
    if (!armed) {
      parent?.handlePanelDisarmed(currentFaultList)
    }
  }
  if (data.panel_exit != state.panel_exit) {
    def exitVal = data.panel_exit ? "on" : "off"
    events << createEvent(name: "exit", value: exitVal)
    parent?.syncActionButtonState("exit", exitVal)
  }
  if (data.panel_bypassed != state.panel_bypassed) {
    events << createEvent(name: "bypassed", value: (data.panel_bypassed ? "on" : "off"))
  }
  if (data.panel_chime != state.panel_chime) {
    def chimeVal = data.panel_chime ? "on" : "off"
    events << createEvent(name: "chime", value: chimeVal)
    parent?.syncActionButtonState("chimeMode", chimeVal)
  }
  if (data.panel_perimeter_only != state.panel_perimeter_only) {
    events << createEvent(name: "perimeterOnly", value: (data.panel_perimeter_only ? "on" : "off"))
  }
  if (data.panel_entry_delay_off != state.panel_entry_delay_off) {
    events << createEvent(name: "entryDelayOff", value: (data.panel_entry_delay_off ? "on" : "off"))
  }
  if (data.panel_alarming != state.panel_alarming) {
    def alarmVal = data.panel_alarming ? "on" : "off"
    events << createEvent(name: "alarming", value: alarmVal)
    parent?.syncActionButtonState("alarmBell", alarmVal)
    parent?.handlePanelAlarmStateChanged("alarm", (data.panel_alarming ? true : false), currentFaultList)
  }
  if (data.panel_powered != state.panel_powered) {
    events << createEvent(name: "powered", value: (data.panel_powered ? "true" : "false"))
  }
  if (data.panel_on_battery != state.panel_on_battery) {
    events << createEvent(name: "onBattery", value: (data.panel_on_battery ? "true" : "false"))
  }
  if (panel_state != state.panel_state) {
    if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- update_state: new state **** ${panel_state} ****"
    events << createEvent(name: "panel_state", value: panel_state)
    events << createEvent(name: "displayStatus", value: formatDisplayStatus(panel_state))
  } else if (!device.currentValue("displayStatus")) {
    events << createEvent(name: "displayStatus", value: formatDisplayStatus(panel_state))
  }

  def alarm_status = "off"
  if (armed) {
    if (data.panel_armed_stay) {
      alarm_status = isNight ? "night" : "stay"
    } else {
      alarm_status = "away"
    }
  }

  if (alarm_status != state.alarm_status) {
    events << createEvent(name: "alarmStatus", value: alarm_status)
    parent?.handleAlarmStatusChanged(alarm_status)
    parent?.syncActionButtonState("armAway", (alarm_status == "away" ? "on" : "off"))
    parent?.syncActionButtonState("armStay", (alarm_status == "stay" ? "on" : "off"))
    parent?.syncActionButtonState("armNight", (alarm_status == "night" ? "on" : "off"))
  }

  def zone_events = build_zone_events(data)
  if (zone_events) {
    events.addAll(zone_events)
  }

  // Persist updated state
  state.panel_state = panel_state
  state.armed = armed
  state.alarm_status = alarm_status
  state.panel_ready = data.panel_ready
  state.panel_armed = data.panel_armed
  state.panel_armed_stay = data.panel_armed_stay
  state.panel_armed_night = isNight ? true : false
  state.panel_exit = data.panel_exit
  state.panel_bypassed = data.panel_bypassed
  state.panel_fire_detected = data.panel_fire_detected
  state.panel_alarming = data.panel_alarming
  state.panel_powered = data.panel_powered
  state.panel_on_battery = data.panel_on_battery
  state.panel_chime = data.panel_chime
  state.panel_perimeter_only = data.panel_perimeter_only
  state.panel_entry_delay_off = data.panel_entry_delay_off

  return events
}

/*** Utility ***/

def parse_json(String body) {
  def events = []
  try {
    def slurper = new JsonSlurper()
    def result = slurper.parseText(body)
    if (result instanceof Map && result.error) {
      def errCode = result.error instanceof Map ? result.error.code : ""
      def errMsg = result.error instanceof Map ? result.error.message : result.error
      log.error "parse_json: AlarmDecoder API error (${errCode}): ${errMsg} — verify API Key in AlarmDecoder UI preferences."
      return events
    }
    if (result?.panel_bypassed instanceof Map) {
      result.panel_bypassed = !result.panel_bypassed.isEmpty()
    }
    events = update_state(result)
    if ((settings?.debugOutput || parent?.debugOutput)) {
      logDebug "parse_json in: ${result}"
      logDebug "parse_json out: ${events}"
    }
  } catch (Exception e) {
    log.error "parse_json: Exception ${e}"
  }
  return events
}

def parse_xml(String body) {
  def events = []
  try {
    def xmlResult = new XmlSlurper().parseText(body)
    def prop = xmlResult.property
    def eventId = prop.eventid.toInteger()

    def resultMap = [
      eventid     : eventId,
      eventmessage: prop.eventmessage.text()
    ]

    // Short-circuit event-only frames to avoid parsing unused panel state XML
    if (eventId == 14) {
      resultMap.rawmessage = prop.rawmessage.text()
    } else if (eventId == 17 || eventId == 18 || eventId == 19) {
      // eventmessage already populated above
    } else if (eventId == 5) {
      resultMap.panel_bypassed = prop.panelstate.panel_bypassed.toBoolean()
    } else if (eventId == 16) {
      resultMap.panel_chime = prop.panelstate.panel_chime.toBoolean()
    } else {
      def ps = prop.panelstate
      resultMap.panel_alarming        = ps.panel_alarming.toBoolean()
      resultMap.panel_armed           = ps.panel_armed.toBoolean()
      resultMap.panel_armed_stay      = ps.panel_armed_stay.toBoolean()
      resultMap.panel_exit            = ps.panel_exit.toBoolean()
      resultMap.panel_bypassed        = ps.panel_bypassed.toBoolean()
      resultMap.panel_fire_detected   = ps.panel_fire_detected.toBoolean()
      resultMap.panel_on_battery      = ps.panel_on_battery.toBoolean()
      resultMap.panel_panicked        = ps.panel_panicked.toBoolean()
      resultMap.panel_powered         = ps.panel_powered.toBoolean()
      resultMap.panel_ready           = ps.panel_ready.toBoolean()
      resultMap.panel_entry_delay_off = ps.panel_entry_delay_off.toBoolean()
      resultMap.panel_perimeter_only  = ps.panel_perimeter_only.toBoolean()
      resultMap.panel_chime           = ps.panel_chime.toBoolean()
      def lastMsg = ps.last_message_received?.text()
      if (lastMsg) {
        resultMap.last_message_received = lastMsg
      }

      if (resultMap.eventmessage?.startsWith('Zone ')) {
        def zones = []
        ps.panel_zones_faulted.z.each { z ->
          zones << z.toInteger()
        }
        resultMap.panel_zones_faulted = zones
      }
    }

    events = update_state(resultMap)
    if ((settings?.debugOutput || parent?.debugOutput)) {
      logDebug "parse_xml in: ${resultMap}"
      logDebug "parse_xml out: ${events}"
    }
  } catch (Exception e) {
    log.error "parse_xml: Exception ${e}"
  }
  return events
}

def subscribeNotifications() {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- subscribeNotifications: ${getDataValue("urn")}"
  def address = parent.getHubURN()
  def obj = [
    method: "SUBSCRIBE",
    path: "/api/v1/alarmdecoder/event?apikey=${_get_api_key()}",
    headers: [
      HOST: getDataValue("urn"),
      CALLBACK: "<http://${address}/notify${callbackPath}>",
      NT: "upnp:event",
      TIMEOUT: "Second-28800"
    ]
  ]
  sendHubCommand(parent.getHubAction(obj, address))
}

private def build_zone_events(data) {
  def events = []
  def current_faults = data.panel_zones_faulted
  if (current_faults == null) {
    return events
  }

  def prev_faults = state.faulted_zones ?: []
  def new_faults = current_faults - prev_faults
  def cleared_faults = prev_faults - current_faults

  if ((settings?.traceOutput || parent?.traceOutput)) {
    logTrace "Current faulted zones: ${current_faults}"
    logTrace "New faults: ${new_faults}"
    logTrace "Cleared faults: ${cleared_faults}"
  }

  if (new_faults || cleared_faults) {
    parent?.handleZonesChanged(new_faults, cleared_faults)

    def sortedZones = current_faults.collect { it.toString().padLeft(2, "0") }.sort()
    def zonesText = sortedZones ? sortedZones.join(", ") : "none"
    def zonesCount = sortedZones.size()

    if (device.currentValue("faultedZones") != zonesText) {
      events << createEvent(name: "faultedZones", value: zonesText)
    }
    if (device.currentValue("faultedZoneCount") != zonesCount) {
      events << createEvent(name: "faultedZoneCount", value: zonesCount)
    }
  }

  state.faulted_zones = current_faults
  return events
}

def send_keys(String keys) {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- send_keys: keys=****"
  def urn = getDataValue("urn")
  def apikey = _get_api_key()
  return hub_http_post(
    urn,
    "/api/v1/alarmdecoder/send?apikey=${apikey}",
    """{ "keys": "${keys}" }"""
  )
}

def hub_http_get(host, path) {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- hub_http_get: host=${host}, path=${redactSecrets(path?.toString())}"
  return parent.getHubAction([
    method: "GET",
    path: path,
    headers: [HOST: host]
  ], host)
}

def hub_http_post(host, path, body) {
  if ((settings?.traceOutput || parent?.traceOutput)) logTrace "--- hub_http_post: host=${host}, path=${redactSecrets(path?.toString())} body=${redactSecrets(body?.toString())}"
  return parent.getHubAction([
    method: "POST",
    path: path,
    headers: [HOST: host, "Content-Type": "application/json"],
    body: body
  ], host)
}

private String redactSecrets(String text) {
  if (!text) return text
  String out = text.replaceAll(/(?i)(apikey=)[^&\s]+/, '$1****')
  out = out.replaceAll(/("keys"\s*:\s*")[^"]*(")/, '$1****$2')
  def userCode = _get_user_code()?.toString()
  if (userCode) {
    out = out.replace(userCode, "****")
  }
  def apiKey = _get_api_key()?.toString()
  if (apiKey) {
    out = out.replace(apiKey, "****")
  }
  return out
}

def _get_user_code() {
  return settings.user_code
}

def _get_api_key() {
  return settings.api_key
}

def getStateValue(key) {
  return state[key]
}

def setLearnedRfxMap(Map rfxMap) {
  state.learnedRfxMap = rfxMap ?: [:]
}

def infoOff() {
  device.updateSetting("infoOutput", [value: "false", type: "bool"])
  log.warn "AlarmDecoder UI: Info logging disabled."
}

def debugOff() {
  device.updateSetting("debugOutput", [value: "false", type: "bool"])
  log.warn "AlarmDecoder UI: Debug logging disabled."
}

def traceOff() {
  device.updateSetting("traceOutput", [value: "false", type: "bool"])
  log.warn "AlarmDecoder UI: Trace logging disabled."
}

/*** Child Device Management (Device-Owned Tree View) ***/

def createChildDevice(String driverName, String dni, Map properties) {
  return addChildDevice(APPNAMESPACE, driverName, dni, properties)
}

def getZoneChildDevice(String dni) {
  return getChildDevice(dni)
}

def getAllZoneChildDevices() {
  return getChildDevices() ?: []
}

def deleteZoneChildDevice(String dni) {
  deleteChildDevice(dni)
}

def rebuildDeviceCaches() {
  parent?.rebuildDeviceCaches()
}

def actionButton(id) {
  parent?.actionButton(id)
}

private String formatDisplayStatus(String panelState) {
  Map style = [
    "ready"           : [bg: "#28A745", fg: "#FFFFFF", text: "Ready"],
    "disarmed"        : [bg: "#28A745", fg: "#FFFFFF", text: "Disarmed"],
    "notready"        : [bg: "#F0AD4E", fg: "#FFFFFF", text: "Not Ready"],
    "armed"           : [bg: "#DC3545", fg: "#FFFFFF", text: "Armed Away"],
    "armed_exit"      : [bg: "#E67E22", fg: "#FFFFFF", text: "Arming Away"],
    "armed_stay"      : [bg: "#DC3545", fg: "#FFFFFF", text: "Armed Stay"],
    "armed_stay_exit" : [bg: "#E67E22", fg: "#FFFFFF", text: "Arming Stay"],
    "armed_night"     : [bg: "#DC3545", fg: "#FFFFFF", text: "Armed Night"],
    "armed_night_exit": [bg: "#E67E22", fg: "#FFFFFF", text: "Arming Night"],
    "alarming"        : [bg: "#B71C1C", fg: "#FFFFFF", text: "ALARMING"],
    "fire"            : [bg: "#D32F2F", fg: "#FFFFFF", text: "FIRE ALARM"]
  ][panelState] ?: [bg: "#6C757D", fg: "#FFFFFF", text: (panelState ?: "Unknown")]
  return "<div style='display:inline-block;padding:4px 12px;border-radius:6px;background-color:${style.bg};color:${style.fg};font-weight:bold;text-align:center;min-width:110px;'>${style.text}</div>"
}

private void checkLowBatteryMessage(String msg) {
  if (!msg) return
  def m = (msg =~ "(?i)\\b(?:LO\\s*BAT|LOW\\s+BAT(?:TERY)?)\\s+(\\d{1,3})\\b")
  if (m.find()) {
    parent?.handlePanelLowBattery(m.group(1))
  }
}

def logInfo(msg) {
  if (settings?.infoOutput || parent?.infoOutput) log.info msg
}

def logDebug(msg) {
  if (settings?.debugOutput || parent?.debugOutput) log.debug msg
}

def logTrace(msg) {
  if (settings?.traceOutput || parent?.traceOutput) log.trace msg
}
