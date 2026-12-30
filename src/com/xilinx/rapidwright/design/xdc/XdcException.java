/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Advanced Micro Devices, Inc.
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

/**
 * An error in a Tcl command or object query, or something in it that is not supported. As in Tcl, it ends the
 * evaluation of the command it is in, which is not applied.
 */
final class XdcException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    static final String INVALID_QUERY = "an object query that is not valid";
    static final String UNSUPPORTED = "an unsupported nested command";

    /** What is wrong, in more detail than the message, or null */
    final String detail;

    XdcException(String reason, String detail) {
        super(reason, null, false, false);
        this.detail = detail;
    }
}
