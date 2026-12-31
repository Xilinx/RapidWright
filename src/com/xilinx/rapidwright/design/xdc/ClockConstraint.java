/*
 * Copyright (c) 2025, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Jakob Wenzel, Technical University of Darmstadt
 *
 * This file is part of RapidWright.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.xilinx.rapidwright.design.xdc;

import java.util.Collections;
import java.util.Locale;

/**
 * A constraint representing a clock
 */
public class ClockConstraint implements Constraint<ClockConstraint>{
    private String clockName;
    private double period;

    private String portName;
    /** The edges, as a Tcl list, or null for a rising one at 0 and a falling one after half the period */
    private final String waveform;

    public ClockConstraint(String clockName, double period, String portName) {
        this(clockName, period, portName, null);
    }

    ClockConstraint(String clockName, double period, String portName, String waveform) {
        this.waveform = waveform;
        this.clockName = clockName;
        this.period = period;
        this.portName = portName;
    }

    @Override
    public ClockConstraint clone() {
        return new ClockConstraint(clockName, period, portName, waveform);
    }

    public String getClockName() {
        return clockName;
    }

    public void setClockName(String clockName) {
        this.clockName = clockName;
    }

    public double getPeriod() {
        return period;
    }

    public void setPeriod(double period) {
        this.period = period;
    }

    public String asXdc() {
        String periodString = String.format(Locale.US, "%.3f", period);
        String waveformString = waveform == null ? "" : " -waveform {" + waveform + "}";
        return "create_clock -period " + periodString + waveformString
                + (clockName == null ? "" : " -name " + XDCTools.quotedName(clockName)) + " "
                + XDCTools.formatObjectQuery("get_ports", Collections.singletonList(portName), true);
    }

    public String getPortName() {
        return portName;
    }

    public void setPortName(String portName) {
        this.portName = portName;
    }
}
