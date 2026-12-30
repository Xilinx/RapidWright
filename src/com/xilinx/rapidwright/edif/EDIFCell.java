/*
 *
 * Copyright (c) 2017-2022, Xilinx, Inc.
 * Copyright (c) 2022-2024, 2026, Advanced Micro Devices, Inc.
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
/**
 *
 */
package com.xilinx.rapidwright.edif;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.device.PartNameTools;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.util.CompactStringMap;

/**
 * Represent a logical cell in an EDIF netlist.  Can
 * be both a leaf cell or a hierarchical cell.
 *
 * Created on: May 11, 2017
 */
public class EDIFCell extends EDIFPropertyObject {

    public static final EDIFName DEFAULT_VIEW = new EDIFName("netlist");

    private EDIFLibrary library;

    // Name-keyed maps without per-entry objects: instances, nets and ports derive their keys from
    // the values (an object must be removed before it is renamed, then added back), while the
    // internal port map stores its keys (port inst names) alongside the nets
    private InstanceMap instances;

    private NetMap nets;

    private PortMap ports;

    private PortNetMap internalPortMap;

    // One final class per map type, so that the JIT compiler can inline keyOf() into lookups
    private static final class InstanceMap extends CompactStringMap<EDIFCellInst> {
        /** True once a shallow copy of the cell shares these cell instances with it */
        boolean isShared;

        InstanceMap() {
            super(true);
        }

        @Override
        protected String keyOf(EDIFCellInst value) {
            return value.getName();
        }
    }

    private static final class NetMap extends CompactStringMap<EDIFNet> {
        /** True once a shallow copy of the cell shares these nets with it */
        boolean isShared;

        NetMap() {
            super(true);
        }

        @Override
        protected String keyOf(EDIFNet value) {
            return value.getName();
        }
    }

    private static final class PortNetMap extends CompactStringMap<EDIFNet> {
        /** True once a shallow copy of the cell shares the nets on its ports with it */
        boolean isShared;
    }

    private static final class PortMap extends CompactStringMap<EDIFPort> {
        PortMap() {
            super(true);
        }

        /** Ports are keyed by bus name, keeping the open bracket of a bus, see {@link #addPort(EDIFPort)} */
        @Override
        protected String keyOf(EDIFPort value) {
            return value.getBusName(true);
        }
    }

    private EDIFName view = DEFAULT_VIEW;

    /**
     * What depends on this cell among the connectivity recorded for the nets of the cells that
     * instantiate it (see {@link EDIFNetConnectivity}), other than through the nets of this cell:
     * null if nothing, {@link EDIFNetConnectivity#LEAF_CELL_USED} if this cell was used as a leaf
     * cell (or its ports for the pins of one), or else the connectivity (a set as kept by
     * {@link EDIFNetConnectivity#addTo(Object, EDIFNetConnectivity)}) of the nets on a port of
     * an instance of this cell that had no net inside this cell.
     */
    private Object connectivityWatchers;

    /**
     * An atomically updated variable to track the number of `EDIFCellInst`
     * objects (attached to a parent cell) that instantiate this cell.
     * Note: this does not track the number of `EDIFHierCellInst` objects
     *       that would exist if the netlist was traversed from the top cell.
     */
    private volatile int nonHierInstantiationCount = 0;
    private static final AtomicIntegerFieldUpdater<EDIFCell> nonHierInstantiationCountUpdater =
            AtomicIntegerFieldUpdater.newUpdater(EDIFCell.class, "nonHierInstantiationCount");

    public EDIFCell(EDIFLibrary lib, String name) {
        super(name);
        if (lib != null) lib.addCell(this);
    }

    /**
     * Shallow Copy constructor - Creates a new EDIFCell object, EDIFCell
     * contents point to orig.
     *
     * @param orig The original cell
     */
    public EDIFCell(EDIFCell orig) {
        this(null, orig);
    }

    /**
     * Shallow Copy constructor - Creates a new EDIFCell object, EDIFCell
     * contents point to orig.
     *
     * @param lib  Destination library of the copied cell.
     * @param orig The original cell
     */
    public EDIFCell(EDIFLibrary lib, EDIFCell orig) {
        super(orig.getName());
        if (lib != null) lib.addCell(this);
        instances = orig.instances;
        nets = orig.nets;
        ports = orig.ports;
        internalPortMap = orig.internalPortMap;
        view = orig.view;
        // From now on, what one of the two cells gets or loses of these is that of the other one
        // too, see contentsToBeAdded() and portConnected()
        if (instances != null) instances.isShared = true;
        if (nets != null) nets.isShared = true;
        if (internalPortMap != null) internalPortMap.isShared = true;
    }

    /**
     * Full Deep Copy Constructor with rename
     *
     * @param lib         Destination library of the new cell
     * @param orig        Prototype of the original cell
     * @param newCellName Name of the new cell copy
     */
    public EDIFCell(EDIFLibrary lib, EDIFCell orig, String newCellName) {
        super(newCellName);
        deepCopyInit(lib, orig, newCellName, true);
    }

    /**
     * Full Deep Copy Constructor with rename and optional inclusion of nets and
     * insts
     *
     * @param lib                 Destination library of the new cell
     * @param orig                Prototype of the original cell
     * @param newCellName         Name of the new cell copy
     * @param includeNetsAndInsts In the deep copy, include copies of all the nets
     *                            and instances
     */
    public EDIFCell(EDIFLibrary lib, EDIFCell orig, String newCellName, boolean includeNetsAndInsts) {
        super(newCellName);
        deepCopyInit(lib, orig, newCellName, includeNetsAndInsts);
    }

    private void deepCopyInit(EDIFLibrary lib, EDIFCell orig, String newCellName, boolean includeNetsAndInsts) {
        if (lib != null) lib.addCell(this);
        if (includeNetsAndInsts && orig.instances != null) {
            for (Entry<String, EDIFCellInst> e : orig.instances.entrySet()) {
                addCellInst(new EDIFCellInst(e.getValue(), this));
            }
        }
        if (orig.ports != null) {
            for (Entry<String, EDIFPort> e : orig.ports.entrySet()) {
                addPort(new EDIFPort(e.getValue()));
            }
        }
        if (includeNetsAndInsts && orig.nets != null) {
            for (Entry<String, EDIFNet> e : orig.nets.entrySet()) {
                EDIFNet net = addNet(new EDIFNet(e.getValue()));
                for (EDIFPortInst prototype : e.getValue().getPortInsts()) {
                    EDIFPortInst newPortInst = new EDIFPortInst(prototype);
                    EDIFPort newPort = null;
                    if (prototype.getCellInst() != null) {
                        newPortInst.setCellInst(getCellInst(prototype.getCellInst().getName()));
                        newPort = newPortInst.getCellInst().getCellType().getPort(prototype.getPort().getBusName(true));
                        if (newPort == null || newPort.getWidth() != prototype.getPort().getWidth()) {
                            newPort = newPortInst.getCellInst().getCellType().getPort(prototype.getPort().getName());
                        }
                    } else {
                        newPort = getPort(prototype.getPort().getBusName(true));
                        if (newPort == null || newPort.getWidth() != prototype.getPort().getWidth()) {
                            newPort = getPort(prototype.getPort().getName());
                        }
                    }

                    newPortInst.setPort(newPort);
                    net.addPortInst(newPortInst);
                }
            }
        }
        view = orig.view;
        setPropertiesMap(orig.createDuplicatePropertiesMap());
    }

    protected EDIFCell() {

    }

    public EDIFCellInst createChildCellInst(String name, EDIFCell reference) {
        return new EDIFCellInst(name, reference, this);
    }

    public EDIFCellInst addNewCellInstUniqueName(String suggestedName, EDIFCell reference) {
        EDIFCellInst i = new EDIFCellInst();
        i.setName(suggestedName);
        i.setCellType(reference);
        return addCellInstUniqueName(i);
    }

    /**
     * Adds the instance to this cell.  Checks for a name collision.
     *
     * @param instance The instance to add to this cell.
     * @return The instance added to the cell.
     */
    public EDIFCellInst addCellInst(EDIFCellInst instance) {
        contentsToBeAdded(instances != null && instances.isShared && instances.isEmpty());
        if (instances == null) instances = new InstanceMap();
        instance.setParentCell(this);
        EDIFCellInst collision = instances.put(instance.getName(), instance);
        if (collision != null && instance != collision) {
            throw new RuntimeException("ERROR: Name collsion inside EDIFCell " +
                    getName() + ", trying to add instance " + instance.getName() +
                    " which already exists inside this cell.");
        }
        return instance;
    }

    /**
     * Ensures that the provided cell instance is added to this cell by renaming it
     * to something unique.
     *
     * @param instance The instance to be added to this cell.
     * @return The instance added to the cell.
     */
    public EDIFCellInst addCellInstUniqueName(EDIFCellInst instance) {
        contentsToBeAdded(instances != null && instances.isShared && instances.isEmpty());
        if (instances == null) instances = new InstanceMap();
        instance.setParentCell(this);
        if (instances.get(instance.getName()) == instance) {
            // Already in this cell: renaming it in place would desynchronize the instance map
            return instance;
        }
        while (instances.containsKey(instance.getName())) {
            instance.setName(instance.getName() + "_" + getLibrary().getNetlist().nameSpaceUniqueCount++);
        }
        instances.put(instance.getName(), instance);
        return instance;
    }

    public EDIFCellInst getCellInst(String name) {
        if (instances == null) return null;
        return instances.get(name);
    }

    /**
     * Adds a net to the cell. Checks for name collisions.
     *
     * @param net The net to add
     * @return The net that was added.
     */
    public EDIFNet addNet(EDIFNet net) {
        contentsToBeAdded(nets != null && nets.isShared && nets.isEmpty());
        if (nets == null) nets = new NetMap();
        net.setParentCell(this);
        EDIFNet collision = nets.put(net.getName(), net);
        if (collision != null && net != collision) {
            throw new RuntimeException("ERROR: Name collision inside EDIFCell " +
                    getName() + ", trying to add net " + net.getName() +
                    " which already exists inside this cell.");
        }
        return net;
    }

    public EDIFNet getNet(EDIFNet net) {
        return getNet(net.getName());
    }

    public EDIFNet getNet(String name) {
        if (nets == null) return null;
        return nets.get(name);
    }

    public EDIFNet removeNet(EDIFNet net) {
        return removeNet(net.getName());
    }

    public EDIFNet removeNet(String name) {
        if (nets == null) return null;
        trackChange(EDIFChangeType.NET_REMOVE, name);
        EDIFNet removedNet = nets.remove(name);
        if (removedNet != null && EDIFNetConnectivity.active) {
            removedNet.connectivityChanged();
            contentsRemoved(nets.isShared && nets.isEmpty());
        }
        return removedNet;
    }

    /**
     * Adds a port to the cell. Checks for naming collisions and throws
     * RuntimeException if it occurs. Single bit ports that are not bussed, are
     * keyed by their full name. Bussed ports, however, have their range truncated
     * to just the opening square bracket so that the port can be retrieved from a
     * valid EDIFPortInst name (range being unknown). For example, bus[3:0] would be
     * keyed by "bus[".
     *
     * @param port The port to add.
     * @return The port that was added.
     */
    public EDIFPort addPort(EDIFPort port) {
        if (ports == null) ports = new PortMap();
        port.setParentCell(this);
        EDIFPort collision = ports.put(port.getBusName(true), port);
        if (collision != null && port != collision) {
            throw new RuntimeException("ERROR: Port name collision on EDIFCell " + getName()
                    + ", trying to add port " + port
                    + ", but the cell already contains ports with the " + "same name: " + collision);
        }
        return port;
    }

    /**
     * Gets a port by bus name (see {@link EDIFPort#getBusName()}). Multi-bit ports
     * need to have closing square bracket and range removed (for example:
     * {@code "bus[3:0]" -> "bus["}). See {@link EDIFCell#addPort(EDIFPort)} for more information.
     *
     * @param name Bus name (ends with '[' to represent a bussed port) of the
     *                port to get. Single bit ports use their entire name.
     * @return The port or null if none exists.
     */
    public EDIFPort getPort(String name) {
        if (ports == null) return null;
        EDIFPort port = ports.get(name);
        // For callers who have a port name and its unknown if its a bus, attempt a check with adding the '[' suffix
        if (port == null && name.charAt(name.length() - 1) != '[') {
            port = ports.get(name + "[");
        }
        return port;
    }

    /**
     * Given a port instance name (not including the name of the cell instance),
     * gets the associated port.
     *
     * @param portInstName
     * @return The port, or null if this cell has no such port.
     */
    public EDIFPort getPortByPortInstName(String portInstName) {
        if (ports == null) return null;
        EDIFPort port = ports.get(portInstName);
        if (port == null && portInstName.charAt(portInstName.length() - 1) == ']') {
            port = ports.get(portInstName.substring(0, portInstName.lastIndexOf('[') + 1));
        }
        return port;
    }

    /**
     * Rename port with name currName to newName.
     *
     * @param currName The current name of the port that will be renamed.
     * @param newName The new name of the port after renaming.
     */
    public void renamePort(String currName, String newName) {
        if (currName.equals(newName)) {
            return;
        }

        EDIFPort port = getPortByPortInstName(currName);

        if (port == null) {
            throw new RuntimeException("Attempting to rename port " + currName
                    + " that does not exist on cell " + getName());
        }

        EDIFPort newPort = new EDIFPort(newName, port.getDirection(), port.getWidth());
        addPort(newPort);

        for (int i : port.getBitBlastedIndices()) {
            EDIFPortInst portInst = port.getInternalPortInstFromIndex(i);
            if (portInst == null) {
                continue;
            }
            EDIFNet net = removeInternalPortMapEntry(portInst.getFullName());
            net.removePortInst(portInst);
            net.createPortInst(newPort, newPort.isBus() ? i : -1);
            addInternalPortMapEntry(newPort.getPortInstNameFromPort(i), net);
        }
        removePort(port);
    }

    public EDIFCellInst createCellInst(String name, EDIFCell parent) {
        return new EDIFCellInst(name, this, parent);
    }

    public EDIFCellInst removeCellInst(EDIFCellInst cellInstance) {
        return removeCellInst(cellInstance.getName());
    }

    public EDIFCellInst removeCellInst(String name) {
        if (instances == null) return null;
        EDIFCellInst removedInstance = instances.remove(name);
        if (removedInstance != null) {
            assert(removedInstance.getParentCell() == this);
            removedInstance.setParentCell(null);
            contentsRemoved(instances.isShared && instances.isEmpty());
        }
        return removedInstance;
    }

    public EDIFNet createNet(String name) {
        EDIFNet net = new EDIFNet(name, this);
        return net;
    }

    public EDIFPort createPort(String name, EDIFDirection direction, int width) {
        EDIFPort p = new EDIFPort(name, direction, width);
        addPort(p);
        return p;
    }

    public EDIFPort createPort(EDIFPort port) {
        return createPort(port.getName(), port.getDirection(), port.getWidth());
    }

    public void rename(String newName) {
        EDIFLibrary lib = getLibrary();
        if (lib != null) {
            lib.removeCell(this);
        }
        setName(newName);
        if (lib != null) {
            lib.addCell(this);
        }
    }

    /**
     * Renames the provided instance i with newName.
     *
     * @param i       Current instance in the cell.
     * @param newName New name for instance i
     * @return The newly renamed instance
     */
    public EDIFCellInst renameCellInst(EDIFCellInst i, String newName) {
        EDIFCellInst inst = getCellInst(i.getName());
        if (inst == null) {
            throw new RuntimeException("ERROR: " +
                    "Couldn't find instance " + i.getName() + " in cell " + getName() +
                    " when trying to rename to " + newName);
        }
        removeCellInst(inst);
        inst.setName(newName);
        addCellInst(inst);
        return inst;
    }

    public void removePort(EDIFPort port) {
        List<String> portObjectsToRemove = new ArrayList<>();
        for (Entry<String, EDIFPort> p : getPortMap().entrySet()) {
            if (p.getValue() == port || p.getValue().getName().equals(port.getName())) {
                portObjectsToRemove.add(p.getKey());
            }
        }
        for (String s : portObjectsToRemove) {
            getPortMap().remove(s);
        }
        trackChange(EDIFChangeType.PORT_REMOVE, port.getName());
    }

    public void moveToLibrary(EDIFLibrary newLibrary) {
        if (library != null) library.removeCell(this);
        newLibrary.addCell(this);
    }

    /**
     * Gets the original view name
     *
     * @return the view
     */
    public String getView() {
        return view.getName();
    }

    /**
     * Gets the EDIFName object representation of the view name
     *
     * @return Gets the EDIFName object storing the view name
     */
    public EDIFName getEDIFView() {
        return view;
    }

    /**
     * @param view the view to set
     */
    public void setView(String view) {
        setView(new EDIFName(view));
    }

    public void setView(EDIFName view) {
        this.view = DEFAULT_VIEW.equals(view) ? DEFAULT_VIEW : view;
    }

    public Collection<EDIFPort> getPorts() {
        if (ports == null) return Collections.emptyList();
        return ports.values();
    }

    public Map<String, EDIFPort> getPortMap() {
        return ports == null ? Collections.emptyMap() : ports;
    }

    public Collection<EDIFCellInst> getCellInsts() {
        if (instances == null) return Collections.emptyList();
        return instances.values();
    }

    public Collection<EDIFNet> getNets() {
        if (nets == null) return Collections.emptyList();
        return nets.values();
    }

    /**
     * Populates an internal map between port-based port ref name,  'bus[3]' or 'clk'.
     *
     * @param portInstName Name from a port ref as generated in @link {@link EDIFPortInst#getPortInstNameFromPort()}
     * @param internalNet  The net inside this cell to match with the port ref name.
     */
    public void addInternalPortMapEntry(String portInstName, EDIFNet internalNet) {
        if (internalPortMap == null) internalPortMap = new PortNetMap();
        EDIFNet oldNet = internalPortMap.put(portInstName, internalNet);
        if (EDIFNetConnectivity.active) {
            internalNetChanged(oldNet, internalNet);
        }
    }

    /**
     * Removes the entry within the cell internal net map (when removing a port on a cell).
     *
     * @param portInstName Name of the port ref to remove
     * @return The net to which the removed port ref belongs, or null if none could be found.
     */
    public EDIFNet removeInternalPortMapEntry(String portInstName) {
        if (internalPortMap == null) return null;
        EDIFNet oldNet = internalPortMap.remove(portInstName);
        if (oldNet != null && EDIFNetConnectivity.active) {
            internalNetChanged(oldNet, null);
        }
        return oldNet;
    }

    /**
     * Drops what is recorded for finding parent nets (see {@link EDIFNetConnectivity}) and
     * depends on the net inside this cell on one of its ports.
     * @param oldNet The net that was on the port, or null if it had none.
     * @param newNet The net that is on the port, or null if it has none.
     */
    private void internalNetChanged(EDIFNet oldNet, EDIFNet newNet) {
        if (oldNet != newNet) {
            if (oldNet != null) {
                oldNet.connectivityChanged();
            }
            if (newNet != null) {
                newNet.connectivityChanged();
            }
        }
        if (newNet != null) {
            portConnected();
        }
        EDIFNetConnectivity.netlistChanged();
    }

    /**
     * To be called when a port of this cell may have got a net inside this cell: drops what is
     * recorded for finding parent nets (see {@link EDIFNetConnectivity}) for the nets on a port
     * of an instance of this cell that had none.
     */
    void portConnected() {
        if (internalPortMap != null && internalPortMap.isShared) {
            // The port is also one of the cell that shares the nets on the ports of this cell (a
            // shallow copy of it, or the cell it is a copy of), which this cell does not know
            resetConnectivity();
            return;
        }
        if (connectivityWatchers != null) {
            Object watchers;
            synchronized (this) {
                watchers = connectivityWatchers;
                connectivityWatchers = null;
            }
            if (watchers == EDIFNetConnectivity.LEAF_CELL_USED) {
                resetConnectivity();
            } else {
                EDIFNetConnectivity.invalidate(watchers);
            }
        }
    }

    /**
     * To be called before a net or a cell instance is added to this cell.
     * @param toSharedEmpty True if it is the first of the nets, or of the cell instances, that
     * this cell shares with another cell: a shallow copy of it, or the cell it is a copy of.
     */
    private void contentsToBeAdded(boolean toSharedEmpty) {
        if (EDIFNetConnectivity.active) {
            // A cell that was used as a leaf cell will no longer be one: this cell, or the one
            // that shares these contents, which this cell does not know
            if (toSharedEmpty || (connectivityWatchers != null && isLeafCellOrBlackBox())) {
                resetConnectivity();
            }
            EDIFNetConnectivity.netlistChanged();
        }
    }

    /**
     * To be called after a net or a cell instance was removed from this cell.
     * @param sharedNowEmpty True if it was the last of the nets, or of the cell instances, that
     * this cell shares with another cell (see {@link #contentsToBeAdded(boolean)}).
     */
    private void contentsRemoved(boolean sharedNowEmpty) {
        if (EDIFNetConnectivity.active) {
            if (sharedNowEmpty || isLeafCellOrBlackBox()) {
                // The pins of the instances of this cell are now leaf cell pins, or those of the
                // cell that shares these contents and has no others
                resetConnectivity();
            }
            EDIFNetConnectivity.netlistChanged();
        }
    }

    /**
     * To be called when the direction of a port of this cell has changed.
     */
    void portDirectionChanged() {
        if (EDIFNetConnectivity.active) {
            if (connectivityWatchers != null) {
                // Whether a pin of a leaf cell is a source depends on its direction
                resetConnectivity();
            }
            EDIFNetConnectivity.netlistChanged();
        }
    }

    /**
     * Drops everything recorded for finding parent nets (see {@link EDIFNetConnectivity}), as it
     * is not known what depends on this cell: in all netlists, as a cell can be instantiated in
     * a netlist other than its own.
     */
    private void resetConnectivity() {
        synchronized (this) {
            connectivityWatchers = null;
        }
        EDIFNetConnectivity.resetAll();
    }

    /**
     * Records that connectivity was computed with a pin of an instance of this cell as a leaf
     * cell pin (or with a port of this cell as the port of a leaf cell pin), so that all of it is
     * dropped once this is no longer a leaf cell, or when the direction of a port of it changes.
     */
    void setConnectivityUsed() {
        if (connectivityWatchers != EDIFNetConnectivity.LEAF_CELL_USED) {
            synchronized (this) {
                // This replaces what is kept for the ports of this cell that have no net inside
                // (see addConnectivityWatcher()), which would not tell of this once it is dropped
                connectivityWatchers = EDIFNetConnectivity.LEAF_CELL_USED;
            }
        }
    }

    /**
     * Records that connectivity was computed with a port of an instance of this cell that has no
     * net inside this cell, so that it is dropped once a port of this cell gets one.
     */
    void addConnectivityWatcher(EDIFNetConnectivity watcher) {
        synchronized (this) {
            Object watchers = connectivityWatchers;
            // A cell that was used as a leaf cell (or its ports for the pins of one) stays known
            // as that: everything is dropped once a port of it gets a net, see portConnected()
            if (watchers != EDIFNetConnectivity.LEAF_CELL_USED) {
                connectivityWatchers = EDIFNetConnectivity.addTo(watchers, watcher);
            }
        }
    }

    /**
     * Gives this leaf cell its own copies of its ports if it shares them with another cell, as a
     * shallow copy does (see {@link #EDIFCell(EDIFLibrary, EDIFCell)}), so that contents can be
     * added to it without modifying the other cell. Port instances that refer to the shared ports
     * are not updated.
     * @return A map from each shared port to its copy, or null if the cell's ports were its own.
     */
    Map<EDIFPort, EDIFPort> unshareLeafCellPorts() {
        if (!isLeafCellOrBlackBox()) {
            throw new IllegalStateException("Cell " + getName() + " is not a leaf cell");
        }
        if (ports == null || ports.values().stream().allMatch(p -> p.getParentCell() == this)) {
            return null;
        }
        PortMap sharedPorts = ports;
        ports = null;
        // A leaf cell has no nets, so any internal port map it has is shared with the other cell
        internalPortMap = null;
        if (EDIFNetConnectivity.active) {
            resetConnectivity();
        }
        Map<EDIFPort, EDIFPort> copies = new IdentityHashMap<>();
        for (EDIFPort port : sharedPorts.values()) {
            copies.put(port, addPort(new EDIFPort(port)));
        }
        return copies;
    }

    public Map<String, EDIFNet> getInternalNetMap() {
        if (internalPortMap == null) return Collections.emptyMap();
        return internalPortMap;
    }

    /**
     * Takes an external (or internal) port ref and returns the corresponding
     * EDIFNet connected inside the cell.
     *
     * @param portInst The external port ref to get the internal net.
     * @return The internal connected net or null if none exists.
     */
    public EDIFNet getInternalNet(EDIFPortInst portInst) {
        return getInternalNet(portInst.getPortInstNameFromPort());
    }

    /**
     * Takes an external (or internal) port name and returns the corresponding
     * EDIFNet connected inside the cell.
     *
     * @param portInstName The external port name to get the internal net.
     * @return The internal connected net or null if none exists.
     */
    public EDIFNet getInternalNet(String portInstName) {
        if (internalPortMap == null) return null;
        return internalPortMap.get(portInstName);
    }

    /**
     * @return the library
     */
    public EDIFLibrary getLibrary() {
        return library;
    }

    /**
     * @param library the library to set
     */
    public void setLibrary(EDIFLibrary library) {
        if (library == null) {
            throw new RuntimeException("ERROR: library argument cannot be null.");
        }
        if (this.library != null && this.library != library) {
            throw new RuntimeException("ERROR: EDIFCell is already attached to a library. Call EDIFLibrary.removeCell() first.");
        }

        this.library = library;
    }

    public void clearLibrary() {
        this.library = null;
    }

    public boolean hasContents() {
        return instances != null || nets != null;
    }

    public boolean isPrimitive() {
        return getLibrary().getName().equals(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME) && isLeafCellOrBlackBox();
    }

    public boolean isMacro() {
        EDIFNetlist n = getLibrary().getNetlist();
        String partName = EDIFTools.getPartName(n);
        Series s = partName != null ? PartNameTools.getPart(partName).getSeries() : null;
        return s == null ? false : Design.getMacroPrimitives(s).containsCell(this);
    }

    public boolean isStaticSource() {
        return isPrimitive() && (isVCCSource() || isGNDSource());
    }

    public boolean isVCCSource() {
        return getName().equals("VCC");
    }

    public boolean isGNDSource() {
        return getName().equals("GND");
    }

    public boolean isLeafCellOrBlackBox() {
        return (instances == null || instances.size() == 0) && (nets == null || nets.size() == 0);
    }

    /**
     * Checks if all the port on the provided cell match and are equal to the ports on this cell.
     * @param cell The other cell to check against.
     * @return True if the ports on each cell match each other, false otherwise.
     */
    public boolean hasCompatibleInterface(EDIFCell cell) {
        return hasCompatibleInterface(cell, false);
    }

    /**
     * Checks if all the port on the provided cell match and are equal to the ports on this cell.
     * @param cell The other cell to check against.
     * @param allowResolvedInouts If true, an inout port on this cell also matches an input or output
     *                            port on the other cell, as when a black box with inout ports is to be
     *                            filled by a cell whose port directions were resolved (Vivado accepts
     *                            this when populating a black box).
     * @return True if the ports on each cell match each other, false otherwise.
     */
    public boolean hasCompatibleInterface(EDIFCell cell, boolean allowResolvedInouts) {
        return getInterfaceMismatches(cell, allowResolvedInouts).isEmpty();
    }

    /**
     * Lists every way in which the ports on the provided cell fail to match the ports on this cell,
     * as {@link #hasCompatibleInterface(EDIFCell, boolean)} checks them: a port on the provided
     * cell that this cell lacks, a port whose name, width or direction differs from its
     * counterpart's, and a port on this cell that the provided cell lacks.
     * @param cell The other cell to check against.
     * @param allowResolvedInouts As for {@link #hasCompatibleInterface(EDIFCell, boolean)}.
     * @return One description per mismatched port, empty if the interfaces match.
     */
    public List<String> getInterfaceMismatches(EDIFCell cell, boolean allowResolvedInouts) {
        Map<String,EDIFPort> portMap = new HashMap<>(ports);
        List<String> mismatches = new ArrayList<>();
        for (EDIFPort port : cell.getPorts()) {
            EDIFPort match = portMap.remove(port.getBusName(true));
            if (match == null) {
                match = portMap.remove(port.getName());
                if (match == null) {
                    mismatches.add("port " + port.getName() + " doesn't exist on " + getName());
                    continue;
                }
            }
            if (!Objects.equals(port.getName(), match.getName())
                    || !Objects.equals(port.getWidth(), match.getWidth())
                    || !isCompatibleDirection(match, port, allowResolvedInouts)) {
                mismatches.add("port " + port.getName() + " mismatch in name/direction/width: "
                        + match.getName() + " " + match.getDirection() + " width "
                        + match.getWidth() + " on " + getName() + ", "
                        + port.getName() + " " + port.getDirection() + " width " + port.getWidth()
                        + " on " + cell.getName());
            }
        }
        for (String portName : portMap.keySet()) {
            mismatches.add("port " + portName + " is missing on " + cell.getName());
        }
        return mismatches;
    }

    /**
     * Checks if a port's direction matches that of the corresponding port on another cell.
     * @param port A port on the cell being checked, such as a black box.
     * @param other The corresponding port on the other cell.
     * @param allowResolvedInouts If true, port being an inout also matches other being an input or
     *                            output, though not any other direction.
     * @return True if the directions match.
     */
    private static boolean isCompatibleDirection(EDIFPort port, EDIFPort other, boolean allowResolvedInouts) {
        if (Objects.equals(port.getDirection(), other.getDirection())) return true;
        return allowResolvedInouts && port.getDirection() == EDIFDirection.INOUT
                && (other.isInput() || other.isOutput());
    }

    /**
     * Deletes internal representation.
     */
    public void makePrimitive() {
        EDIFNetlist netlist = getNetlist();
        if (netlist != null && netlist.isTrackingCellChanges()) {
            for (EDIFCellInst inst : getCellInsts()) {
                netlist.trackChange(this, EDIFChangeType.CELL_INST_REMOVE, inst.getName());
            }
            for (EDIFNet net : getNets()) {
                netlist.trackChange(this, EDIFChangeType.NET_REMOVE, net.getName());
            }
        }
        for (EDIFCellInst instance : getCellInsts()) {
            instance.getCellType().decrementNonHierInstantiationCount();
        }
        instances = null;
        nets = null;
        internalPortMap = null;
        if (EDIFNetConnectivity.active) {
            // It is a leaf cell from now on
            resetConnectivity();
        }
    }


    public static final byte[] EXPORT_CONST_CELL_BEGIN = "   (cell ".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_CELLTYPE = " (celltype GENERIC)\n     (view ".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_VIEWTYPE = " (viewtype NETLIST)\n       (interface \n".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_INTERFACE_END = "       )\n".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_CONTENTS = "       (contents\n".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_CONTENTS_END = "       )\n".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_VIEW_END = "     )\n".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_CELL_END = "   )\n".getBytes(StandardCharsets.UTF_8);
    public static final byte[] EXPORT_CONST_PROP_INDENT = "           ".getBytes(StandardCharsets.UTF_8);

    /**
     * Writes this cell as EDIF, as it is (see {@link #exportEDIF(OutputStream, EDIFWriteLegalNameCache, boolean,
     * EDIFCollapsedView)}).
     * <p>
     * Netlists are not written with this method, but with the 4-argument one, so overriding this method has no
     * effect when a netlist is written: override that one instead.
     * @param os The stream to write to.
     * @param cache The cache of legal EDIF names.
     * @param stable If true, the contents of this cell are written in sorted order.
     */
    public void exportEDIF(OutputStream os, EDIFWriteLegalNameCache<?> cache, boolean stable) throws IOException {
        exportEDIF(os, cache, stable, null);
    }

    /**
     * Writes this cell as EDIF, as it is in the given view of the netlist with its macros collapsed.
     * @param os The stream to write to.
     * @param cache The cache of legal EDIF names.
     * @param stable If true, the contents of this cell are written in sorted order.
     * @param collapsedView The view of the netlist with its macros collapsed, or null to write this
     *                      cell as it is. Netlists are written with this method (see
     *                      {@link EDIFNetlist#exportEDIF(OutputStream, boolean)}), so it is this
     *                      method, and not the 3-argument one, that a subclass must override to change
     *                      how its cells are written as part of a netlist.
     */
    public void exportEDIF(OutputStream os, EDIFWriteLegalNameCache<?> cache, boolean stable,
            EDIFCollapsedView collapsedView) throws IOException {
        os.write(EXPORT_CONST_CELL_BEGIN);
        if (collapsedView == null) {
            exportEDIFName(os, cache);
        } else {
            String name = collapsedView.getName(this);
            exportSomeEDIFName(os, name, cache.getEDIFRename(name));
        }
        os.write(EXPORT_CONST_CELLTYPE);
        view.exportEDIFName(os, cache);
        os.write(EXPORT_CONST_VIEWTYPE);
        for (EDIFPort port : EDIFTools.sortIfStable(getPorts(), stable)) {
            port.exportEDIF(os, cache, stable);
        }
        os.write(EXPORT_CONST_INTERFACE_END); // Interface end
        if (hasContents() && (collapsedView == null || !collapsedView.isCollapsed(this))) {
            os.write(EXPORT_CONST_CONTENTS);
            for (EDIFCellInst i : EDIFTools.sortIfStable(getCellInsts(), stable)) {
                i.exportEDIF(os, cache, stable, collapsedView);
            }
            for (EDIFNet n : EDIFTools.sortIfStable(getNets(), stable)) {
                n.exportEDIF(os, cache, stable);
            }
            os.write(EXPORT_CONST_CONTENTS_END); // Contents end
        }
        if (getPropertyCount() > 0) {
            os.write('\n');
            exportEDIFProperties(os, EXPORT_CONST_PROP_INDENT, cache, stable);
        }
        os.write(EXPORT_CONST_VIEW_END); // View end
        os.write(EXPORT_CONST_CELL_END); // Cell end
    }

    public void exportEDIF(OutputStream os, EDIFWriteLegalNameCache<?> cache) throws IOException{
        exportEDIF(os, cache, false);
    }

    /**
     * Recursively finds all leaf cell descendants of this cell
     *
     * The returned EDIFHierCellInsts are relative to this cell.
     *
     * @return A list of all leaf cell descendants of this cell
     */
    public List<EDIFHierCellInst> getAllLeafDescendants() {
        return getAllLeafDescendants(null);
    }

    /**
     * Recursively finds all leaf cell descendants of this cell
     *
     * @param parentInstance Parent name or prefix name for all leaf cell descendants to be
     *                       added.  Is not error checked against netlist because the context is not available.
     * @return A list of all leaf cell descendants of this cell
     */
    public List<EDIFHierCellInst> getAllLeafDescendants(EDIFHierCellInst parentInstance) {
        List<EDIFHierCellInst> leafCells = new ArrayList<>();

        if (!hasContents()) return leafCells;

        Queue<EDIFHierCellInst> toProcess = new LinkedList<EDIFHierCellInst>();
        for (EDIFCellInst inst : getCellInsts()) {
            if (parentInstance == null) {
                toProcess.add(EDIFHierCellInst.createRelative(inst));
            } else {
                toProcess.add(parentInstance.getChild(inst));
            }
        }

        while (!toProcess.isEmpty()) {
            EDIFHierCellInst curr = toProcess.poll();
            if (curr.getCellType().isPrimitive()) {
                leafCells.add(curr);
            } else {
                curr.addChildren(toProcess);
            }
        }
        return leafCells;
    }

    public EDIFNetlist getNetlist() {
        EDIFLibrary lib = getLibrary();
        return lib != null ? lib.getNetlist() : null;
    }

    public void trackChange(EDIFChangeType type, String name) {
        EDIFNetlist netlist = getNetlist();
        if (netlist != null) {
            netlist.trackChange(this, type, name);
        }
    }

    public EDIFPort getPortByLegalName(String name, EDIFReadLegalNameCache cache) {
        EDIFPort port = getPort(name);
        if (port != null) {
            return port;
        }
        // Finding by EDIFName is O(n), but n is generally small and alternative to building
        // a map for this single search ends up taking longer
        for (Map.Entry<String,EDIFPort> e : getPortMap().entrySet()) {
            if (cache.getLegalEDIFName(e.getValue()).equals(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    /**
     * Sorts the port instances of all nets and cell instances of this cell, after a batch of
     * deferred-sort additions (see {@link EDIFNet#addPortInst(EDIFPortInst, boolean)}). This also
     * trims their unused capacity.
     */
    public void sortEDIFPortInstLists() {
        for (EDIFNet net : getNets()) {
            net.sortPortInsts();
        }
        for (EDIFCellInst inst : getCellInsts()) {
            inst.sortPortInsts();
        }
    }

    /**
     * Trims the backing capacity of the port instance storage of all nets and
     * cell instances of this cell down to their current size. The arrays are
     * built via incremental insertion (which leaves unused capacity slack),
     * so calling this after a netlist is fully
     * loaded reclaims that slack. This is purely a memory optimization and does
     * not change the contents of any list.
     */
    public void trimEDIFPortInstLists() {
        for (EDIFNet net : getNets()) {
            net.trimPortInsts();
        }
        for (EDIFCellInst inst : getCellInsts()) {
            inst.trimPortInsts();
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        if (!super.equals(o)) return false;
        EDIFCell edifCell = (EDIFCell) o;
        return Objects.equals(library, edifCell.library);
    }

    @Override
    public int hashCode() {
        // Same value as Objects.hash(super.hashCode(), library), without boxing the int or allocating varargs
        return 31 * (31 + super.hashCode()) + Objects.hashCode(library);
    }

    /**
     * Atomically increment instance count of this cell.
     */
    public void incrementNonHierInstantiationCount() {
        nonHierInstantiationCountUpdater.incrementAndGet(this);
    }

    /**
     * Atomically decrement instance count of this cell.
     */
    public void decrementNonHierInstantiationCount() {
        nonHierInstantiationCountUpdater.getAndDecrement(this);
    }

    /**
     * @return The number of times this cell has been instantiated.
     */
    public int getNonHierInstantiationCount() {
        return nonHierInstantiationCountUpdater.get(this);
    }

    /**
     * True if this cell is instantiated no more than once.
     */
    public boolean isUniquified() {
        return getNonHierInstantiationCount() <= 1;
    }

    /**
     * Checks if this cell and the provided cell have the same set of ports.
     * Port names that are the same except for starting with EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE ("[]") are
     * considered equivalent for the purpose of cells having a matching set of ports.
     *
     * @param other The other cell to match against.
     * @return True if the set of ports on both this cell and the other cell match
     *         exactly. False otherwise.
     */
    public boolean matchesInterface(EDIFCell other) {
        if (getPorts().size() != other.getPorts().size()) {
            return false;
        }
        Map<String, EDIFPort> otherPorts = other.getPortMap();
        for (EDIFPort port : getPorts()) {
            EDIFPort otherPort = otherPorts.get(port.getBusName(true));
            if (otherPort == null) {
                otherPort = otherPorts.get(EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE
                        + port.getBusName(true));
            }
            if (otherPort == null || port.getWidth() != otherPort.getWidth()
                    || port.getDirection() != otherPort.getDirection()) {
                return false;
            }
        }
        return true;
    }
}

