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

package com.xilinx.rapidwright.design.xdc.parser;

import java.util.Objects;

import com.xilinx.rapidwright.design.blocks.PBlockRange;
import com.xilinx.rapidwright.design.xdc.PBlockConstraint;
import com.xilinx.rapidwright.design.xdc.XDCConstraints;
import com.xilinx.rapidwright.device.Device;

import tcl.lang.Command;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclObject;

public class ResizePBlockCommand implements Command {
    private final XDCConstraints constraints;
    private Device dev;

    public ResizePBlockCommand(XDCConstraints constraints, Device dev) {
        this.constraints = constraints;
        this.dev = dev;
    }
    @Override
    public void cmdProc(Interp interp, TclObject[] objv) throws TclException {
        String pblockName = null;
        String toAdd = null;
        for (int i = 1; i < objv.length; i++) {
            if (!TclHashIdentifiedObject.isNonFlagObjectArg(interp, objv[i]) && objv[i].toString().startsWith("-")) {
                switch (objv[i].toString()) {
                    case "-quiet":
                    case "-verbose":
                        break;
                    case "-add":
                        if (toAdd != null) {
                            throw new RuntimeException("multiple -add calls");
                        }
                        toAdd = objv[++i].toString();
                        break;
                    default:
                        throw new RuntimeException("unsupported resize_block mode " + objv[i]);
                }
            } else {
                DesignObject<?> obj = DesignObject.requireUnwrapTclObject(interp, objv[i], null);
                if (!(obj instanceof NameDesignObject) || ((NameDesignObject<?>) obj).getType() != ObjType.PBlock) {
                    throw new RuntimeException("expected pblock but got " + obj.toXdc());
                }
                pblockName = ((NameDesignObject<?>) obj).requireOneObject();
            }
        }

        if (pblockName == null) {
            throw new RuntimeException("pblock name is null");
        }
        PBlockConstraint constraint = Objects.requireNonNull(constraints.getPBlockConstraints().get(pblockName));

        // Handle multiple ranges in the same command
        String[] ranges = toAdd.split("\\s+");
        for (String range : ranges) {
            constraint.getPblock().add(new PBlockRange(dev, range));
        }

    }
}
