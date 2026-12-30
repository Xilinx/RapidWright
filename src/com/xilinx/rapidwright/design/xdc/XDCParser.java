/*
 * Copyright (c) 2017-2022, Xilinx, Inc.
 * Copyright (c) 2022, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Xilinx Research Labs.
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

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.util.FileTools;

/**
 * Parses the constraints of an XDC file into {@link XDCConstraints}, from which they can be written again. The file is
 * evaluated as Tcl (see {@link XdcInterpreter}), so variables and control flow are possible.
 * <p>
 * Properties of cells and nets, package pins, clocks of ports and pblocks are available as such. Any other command is
 * converted back to text and returned as {@link UnsupportedConstraintElement}s, with the names of the objects that its
 * queries return where the netlist has what they ask for.
 * <p>
 * Without a netlist, a query for objects by name gives these names (which may be patterns), and all others are left
 * as they are.
 * <p>
 * Created on: Jul 27, 2015
 */
public class XDCParser {

    /**
     * Parse XDC
     * @param dev the device, or null
     * @param lines XDC content
     * @param netlist the netlist to find the objects of the constraints in, or null
     * @return parsed constraints
     */
    public static XDCConstraints parseXDC(Device dev, List<String> lines, EDIFNetlist netlist) {
        XDCConstraints constraints = new XDCConstraints();
        new XdcInterpreter(netlist, new HashMap<>(), getHandler(constraints, dev, netlist)).read(lines);
        return constraints;
    }

    /**
     * Gets what {@link #parseXDC} reads constraints with, to read them in one pass with something else.
     * @param constraints what to add the constraints to
     * @param dev the device, or null
     * @param netlist the netlist that the interpreter has, or null
     * @return the handler
     */
    public static XdcInterpreter.Handler getHandler(XDCConstraints constraints, Device dev, EDIFNetlist netlist) {
        return new XdcConstraintReader(constraints, dev, netlist != null);
    }

    /**
     * @param fileName Name of the XDC file to parse
     * @param dev the design
     * @param netlist optional netlist to enable more advanced get_cells calls
     * @return A map of port names to package pin information.
     */
    public static XDCConstraints parseXDC(String fileName, Device dev, EDIFNetlist netlist){
        return parseXDC(dev, FileTools.getLinesFromTextFile(fileName), netlist);
    }

    /**
     * @param fileName Name of the XDC file to parse
     * @param design The design
     * @return A map of port names to package pin information.
     */
    public static XDCConstraints parseXDC(String fileName, Design design){
        return parseXDC(fileName, design.getDevice(), design.getNetlist());
    }

    /**
     * @param fileName Name of the XDC file to parse
     * @param dev the device
     * @return A map of port names to package pin information.
     */
    public static XDCConstraints parseXDC(String fileName, Device dev){
        return parseXDC(fileName, dev, null);
    }

    public static void writeXDC(List<String> constraints, OutputStream out){
        if(constraints == null) return;
        try {
            for(String s : constraints){
                out.write(s.getBytes());
                out.write('\n');
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
