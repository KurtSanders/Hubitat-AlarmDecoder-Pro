/**
 *  Virtual Momentary Switch Indicator for alarm panel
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
 *    - Fixed parent.debug reference to parent?.debugOutput.
 */

import groovy.transform.Field
@Field static final String APPNAMESPACE = "kurtsanders"
@Field static final String VERSION = "1.0.0"

metadata {
  definition(
    name: "AlarmDecoder action button indicator",
    namespace: "kurtsanders",
    author: "Kurt Sanders") {
    capability "Switch"
    capability "Momentary"
    command "push"
    command "on"
    command "off"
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
      required: false)
  }
}

def installed() {
  updateDataValues()
}

def updated() {
  updateDataValues()
}

private void updateDataValues() {
  updateDataValue("invert", invert?.toString() ?: "false")
  updateDataValue("zone", zone != null ? zone.toString() : null)
  parent?.rebuildDeviceCaches()
}

def push() {
  if (parent?.debugOutput) {
    log.debug "AlarmDecoderActionButtonIndicator: Executing 'actionButton'"
  }
  parent.actionButton(device.getDeviceNetworkId())
}

def on() {
  push()
}

def off() {
  push()
}
