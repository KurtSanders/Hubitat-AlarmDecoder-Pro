/**
 *  Virtual Contact Sensor for alarm panel zones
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
 *  v1.0.0 - 2026-12-28 - Kurt Sanders
 *    - Ownership/namespace moved to kurtsanders; new version sequence started.
 *    - Added parent device cache rebuild hook on installed()/updated().
 *    - Guarded debug logging with parent?.debugOutput.
 */

import groovy.transform.Field
@Field static final String APPNAMESPACE = "kurtsanders"
@Field static final String VERSION = "1.0.0"

metadata {
  definition(
    name: "AlarmDecoder virtual contact sensor",
    namespace: "kurtsanders",
    author: "Kurt Sanders") {
    capability "Contact Sensor"
    capability "Tamper Alert"
    attribute "low_battery", "bool"
    command(
      "setZone",
      [
        [
          "name": "Set Zone",
          "description": "Set Zone to either closed or open:",
          "type": "ENUM",
          "constraints": ["closed", "open"]
        ]
      ]
    )
  }

  preferences {
    input(
      name: "invert",
      type: "bool",
      title: "Invert signal [true,false]",
      description: "Invert signal [true,false]. Changes ON/OFF,OPEN/CLOSE,DETECTED/CLEAR",
      required: false)
    input(
      name: "zone",
      type: "number",
      title: "Zone Number",
      description: "Zone # required for zone events.",
      required: true)
    input(
      name: "serial",
      type: "string",
      title: "Serial Number",
      submitOnChange: true,
      description: "The serial number of an RF device.",
      required: false)
    if (serial != null) {
      input(
        name: "zoneLoop",
        type: "number",
        title: "Zone Loop",
        range: "1..4",
        description: "The loop to use for zone open/close.",
        required: true)
      input(
        name: "tamperLoop",
        type: "number",
        title: "Tamper Loop",
        range: "1..4",
        description: "The loop to use to detect tamper.",
        defaultValue: 4,
        required: false)
    }
  }
}

def installed() {
  updateDataValues()
}

def updated() {
  updateDataValues()
  if (parent?.debugOutput) log.debug "zone = ${zone}"
}

private void updateDataValues() {
  updateDataValue("invert", invert?.toString() ?: (getDataValue("invert") ?: "false"))
  if (zone != null) updateDataValue("zone", zone.toString())
  if (serial != null) updateDataValue("serial", serial)
  if (zoneLoop != null) updateDataValue("zoneLoop", zoneLoop.toString())
  if (tamperLoop != null) updateDataValue("tamperLoop", tamperLoop.toString())
  parent?.rebuildDeviceCaches()
}

def setZone(String state) {
  def descMap = [
    'closed': "Was Closed",
    'open': "Was Opened",
    'alarm': "Alarm Triggered"
  ]
  def desc = descMap."${state}"
  sendEvent(name: "contact", value: "${state}", descriptionText: "${desc}")
}
