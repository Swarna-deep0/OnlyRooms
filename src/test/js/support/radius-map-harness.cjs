"use strict";

const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

// Execute the production map script with deterministic time and observable DOM,
// requests and MapLibre callbacks. This is not a visual/browser-layout test.
class Element {
    constructor(tag = "div", id = "") {
        this.tagName = tag.toUpperCase();
        this.id = id;
        this.children = [];
        this.parentNode = null;
        this.attributes = new Map();
        this.listeners = new Map();
        this.dataset = {};
        this.style = {setProperty(name, value) { this[name] = value; }};
        this.className = "";
        this._text = "";
        this.value = "";
        this.checked = false;
        this.hidden = false;
        this.disabled = false;
        this.clientWidth = 1000;
        this.clientHeight = 700;
        this.mutations = 0;
        this.classList = {
            add: (...values) => { this.className = [...new Set([...this.classes(), ...values])].join(" "); },
            remove: (...values) => { this.className = this.classes().filter(item => !values.includes(item)).join(" "); },
            contains: value => this.classes().includes(value),
            toggle: (value, force) => {
                const enabled = force ?? !this.classes().includes(value);
                if (enabled) this.classList.add(value); else this.classList.remove(value);
                return enabled;
            }
        };
    }
    classes() { return this.className.split(/\s+/).filter(Boolean); }
    get parentElement() { return this.parentNode; }
    get isConnected() { return !!this.parentNode; }
    get firstChild() { return this.children[0] || null; }
    get lastChild() { return this.children.at(-1) || null; }
    get nextSibling() {
        return this.parentNode?.children[this.parentNode.children.indexOf(this) + 1] || null;
    }
    get textContent() { return this._text + this.children.map(child => child.textContent).join(""); }
    set textContent(value) {
        this._text = String(value);
        for (const child of this.children) child.parentNode = null;
        this.children = [];
        this.mutations++;
    }
    setAttribute(name, value) {
        this.attributes.set(name, String(value));
        if (name === "class") this.className = String(value);
    }
    getAttribute(name) { return this.attributes.get(name) ?? null; }
    removeAttribute(name) { this.attributes.delete(name); }
    append(...nodes) { for (const node of nodes) this.appendChild(node); }
    appendChild(node) { return this.insertBefore(node, null); }
    insertBefore(node, reference) {
        if (node === reference) return node;
        node.remove();
        const index = reference ? this.children.indexOf(reference) : this.children.length;
        if (index < 0) throw new Error("Reference node is not a child");
        this.children.splice(index, 0, node);
        node.parentNode = this;
        this.mutations++;
        return node;
    }
    removeChild(node) { if (node.parentNode !== this) throw Error("Not a child"); node.remove(); return node; }
    replaceChild(next, old) { this.insertBefore(next, old); old.remove(); return old; }
    replaceChildren(...nodes) {
        for (const child of [...this.children]) child.remove();
        this._text = "";
        this.append(...nodes);
        this.mutations++;
    }
    remove() {
        if (!this.parentNode) return;
        const parent = this.parentNode;
        parent.children.splice(parent.children.indexOf(this), 1);
        this.parentNode = null;
        parent.mutations++;
    }
    contains(node) { return node === this || this.children.some(child => child.contains(node)); }
    matches(selector) {
        if (selector.startsWith(".")) return this.classes().includes(selector.slice(1));
        if (selector.startsWith("#")) return this.id === selector.slice(1);
        return this.tagName === selector.toUpperCase();
    }
    querySelectorAll(selector) {
        const found = [];
        for (const child of this.children) {
            if (child.matches(selector)) found.push(child);
            found.push(...child.querySelectorAll(selector));
        }
        return found;
    }
    querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
    closest(selector) { return this.matches(selector) ? this : this.parentNode?.closest(selector) || null; }
    addEventListener(name, fn) {
        if (!this.listeners.has(name)) this.listeners.set(name, []);
        this.listeners.get(name).push(fn);
    }
    removeEventListener(name, fn) {
        this.listeners.set(name, (this.listeners.get(name) || []).filter(item => item !== fn));
    }
    dispatchEvent(event) {
        if (!event.target) event.target = this;
        for (const fn of this.listeners.get(event.type) || []) fn(event);
        return true;
    }
    emit(type, values = {}) { this.dispatchEvent({type, preventDefault() {}, ...values}); }
    click() { this.emit("click"); }
    getBoundingClientRect() { return {x:0, y:0, left:0, top:0, width:this.clientWidth, height:this.clientHeight, right:this.clientWidth, bottom:this.clientHeight}; }
    getTotalLength() { return 180; }
    getPointAtLength(distance) { return {x:34, y:168 - distance}; }
    getScreenCTM() { return {inverse: () => ({})}; }
    createSVGPoint() { return {x:0,y:0,matrixTransform() {return {x:this.x,y:this.y};}}; }
    setPointerCapture() {}
    releasePointerCapture() {}
    cloneNode(deep = false) {
        const clone = new Element(this.tagName, this.id);
        clone.className = this.className;
        clone._text = this._text;
        if (deep) clone.append(...this.children.map(child => child.cloneNode(true)));
        return clone;
    }
}

function createHarness({radius = 17, reducedMotion = false, width = 1000, height = 700} = {}) {
    let now = 0;
    let taskId = 0;
    const timers = new Map();
    const frames = new Map();
    const requests = [];
    const warnings = [];
    const events = new Map();
    const nodes = new Map();
    const root = new Element("body");
    const mapNode = new Element("div", "map");
    mapNode.clientWidth = width; mapNode.clientHeight = height;
    nodes.set("map", mapNode); root.append(mapNode);
    const selectors = new Map();
    for (const className of ["app-container", "map-section", "radius-control", "radius-limits", "preview-gallery"]) {
        const node = new Element(); node.className = className;
        selectors.set("." + className, node); root.append(node);
    }
    const getNode = id => {
        if (!nodes.has(id)) {
            const node = new Element(id === "radiusSlider" ? "input" : "div", id);
            nodes.set(id, node); root.append(node);
        }
        return nodes.get(id);
    };
    getNode("radiusSlider").value = String(radius);
    getNode("radiusSlider").min = "1";
    getNode("radiusSlider").max = "25";
    getNode("hotelDetails").hidden = true;
    const arcSvg = new Element("svg"); arcSvg.className = "radius-arc-svg";
    const arcTrack = new Element("path"); arcTrack.className = "radius-arc-track";
    arcSvg.append(arcTrack); getNode("radiusArcControl").append(arcSvg);
    const document = {
        hidden: false,
        body: root,
        getElementById: getNode,
        createElement: tag => new Element(tag),
        createElementNS: (_, tag) => new Element(tag),
        querySelector: selector => selectors.get(selector) || root.querySelector(selector),
        querySelectorAll: selector => root.querySelectorAll(selector),
        addEventListener: (...args) => root.addEventListener(...args),
        dispatchEvent: event => root.dispatchEvent(event)
    };
    const sourceUpdates = [];
    const cameraUpdates = [];
    const cameraBounds = [];
    const sources = new Map();
    const markers = new Set();
    let padding = {top:0, bottom:0, left:0, right:0};
    let zoom = 10;
    const map = {
        addControl() {}, resize() {}, stop() {},
        getContainer: () => mapNode,
        getCanvasContainer: () => mapNode,
        getCanvas: () => mapNode,
        getPadding: () => padding,
        setPadding: value => {padding = value;},
        getMinZoom: () => 0,
        getZoom: () => zoom,
        getCenter: () => ({lng:0,lat:0}),
        getBearing: () => 0,
        getPitch: () => 0,
        cameraForBounds(bounds, options) {
            cameraBounds.push({bounds,options,padding:{...padding}});
            const span = Math.max(1e-12, bounds.ne[1] - bounds.sw[1]);
            return {center:[0,0], zoom: Math.log2(180 / span)};
        },
        jumpTo(value) { zoom = value.zoom; cameraUpdates.push({at:now,...value}); },
        flyTo(value) { this.jumpTo(value); },
        project(coordinates) { return {x:width/2+coordinates[0],y:height/2-coordinates[1]}; },
        addSource(id, value) {
            sources.set(id, {
                data: value.data,
                loaded: true,
                setData(data) {
                    this.data = data;
                    this.loaded = false;
                    sourceUpdates.push({at:now, source:id, data});
                    return this;
                }
            });
        },
        getSource: id => sources.get(id),
        isSourceLoaded: id => Boolean(sources.get(id)?.loaded),
        addLayer() {},
        on(name, fn) {
            if (!events.has(name)) events.set(name, []);
            events.get(name).push(fn);
            return this;
        },
        off(name, fn) { events.set(name, (events.get(name) || []).filter(item => item !== fn)); return this; },
        once(name, fn) {
            const once = value => {this.off(name, once);fn(value);};
            return this.on(name, once);
        },
        emit(name, value = {}) { for (const fn of [...events.get(name) || []]) fn(value); }
    };
    class Marker {
        constructor({element}) { this.element = element; this.coordinates = null; }
        setLngLat(coordinates) {this.coordinates = coordinates;return this;}
        addTo() {markers.add(this);mapNode.append(this.element);return this;}
        remove() {markers.delete(this);this.element.remove();return this;}
        getElement() {return this.element;}
    }
    class Popup {
        constructor() {this.element = new Element();}
        setLngLat(coordinates) {this.coordinates = coordinates;return this;}
        setDOMContent(node) {this.element.append(node);return this;}
        addTo() {mapNode.append(this.element);return this;}
        getElement() {return this.element;}
        remove() {this.element.remove();return this;}
    }
    const windowNode = new Element();
    const timeout = (fn, delay = 0) => {
        const id = ++taskId; timers.set(id, {fn, due:now + Number(delay), repeat:false}); return id;
    };
    const interval = (fn, delay) => {
        const id = ++taskId; timers.set(id, {fn, due:now + Number(delay), repeat:Number(delay)}); return id;
    };
    const window = {
        innerWidth: width,
        matchMedia: query => ({matches: query.includes("reduced-motion") ? reducedMotion : width <= 700}),
        addEventListener: (...args) => windowNode.addEventListener(...args),
        removeEventListener: (...args) => windowNode.removeEventListener(...args),
        dispatchEvent: event => windowNode.dispatchEvent(event),
        OnlyRoomsDiscoveryRefresh: {subscribe(fn) {window.discoveryRefresh = fn;return () => {}; }},
        OnlyRoomsCustomerLocation: {locate() {},search() {}},
        OnlyRoomsCustomerAccount: {setMapProperty() {}},
        location: {assign() {},href:"http://localhost:8081/"}
    };
    const env = {
        window, document, navigator:{}, Element, HTMLElement:Element,
        URLSearchParams, AbortController, AbortSignal,
        Event: class {constructor(type, options) {this.type=type;Object.assign(this,options);} preventDefault() {}},
        performance: {now: () => now},
        setTimeout: timeout, clearTimeout: id => timers.delete(id),
        setInterval: interval, clearInterval: id => timers.delete(id),
        requestAnimationFrame: fn => {const id=++taskId;frames.set(id,fn);return id;},
        cancelAnimationFrame: id => frames.delete(id),
        console: {log() {},warn(...args) {warnings.push(args);},error(...args) {warnings.push(args);}},
        maplibregl: {
            Map: function() {return map;},
            NavigationControl: class {}, Marker, Popup,
            LngLatBounds: class {constructor(sw,ne) {this.sw=sw;this.ne=ne;}}
        },
        fetch(url, options) {
            return new Promise((resolve,reject) => requests.push({url,options,resolve,reject}));
        }
    };
    Object.assign(window, {requestAnimationFrame:env.requestAnimationFrame,cancelAnimationFrame:env.cancelAnimationFrame,setTimeout:timeout,clearTimeout:env.clearTimeout});
    const context = vm.createContext(env);
    const source = fs.readFileSync(path.join(__dirname,"../../../main/resources/static/js/map.js"),"utf8");
    vm.runInContext(source, context, {filename:"map.js"});
    const run = code => vm.runInContext(code,context);
    run("mapLoaded = true; currentLocation = [0,0]; initializeRadiusCircle(); resetRadiusMotion(); updateRadiusCircle(); fitMapToSearchRadius();");
    function frame(at) {
        now = at;
        const scheduled = [...frames.values()]; frames.clear();
        for (const fn of scheduled) fn(now);
    }
    function advanceTimers(at) {
        let loops = 0;
        for (;;) {
            const next = [...timers].filter(([,task]) => task.due <= at)
                .sort((a,b) => a[1].due-b[1].due)[0];
            if (!next) break;
            if (++loops > 1000) throw Error("Timer loop");
            now = next[1].due;
            timers.delete(next[0]);
            if (next[1].repeat) timers.set(next[0],{...next[1],due:now+next[1].repeat});
            next[1].fn();
        }
        now = at;
    }
    async function respond(index, data, status = 200) {
        requests[index].resolve({ok:status>=200&&status<300,status,json:async()=>data});
        await flush();
    }
    async function flush() { for (let i=0;i<8;i++) await Promise.resolve(); }
    function acknowledge(id = "search-radius", {loaded = true} = {}) {
        if (sources.has(id)) sources.get(id).loaded = loaded;
        map.emit("sourcedata",{sourceId:id,sourceDataType:"content",isSourceLoaded:loaded});
    }
    function select(value, {dragging = true} = {}) {
        const slider = getNode("radiusSlider");
        if (dragging) slider.emit("pointerdown");
        slider.value = String(value); slider.emit("input");
        if (!dragging) slider.emit("change");
    }
    function release() {windowNode.emit("pointerup");}
    function animateUntil(at, frameRate = 60) {
        const step = 1000/frameRate;
        for (let time=now+step;time<at;time+=step) frame(time);
        frame(at);
    }
    return {run,env,context,getNode,document,window,map,markers,timers,frames,requests,
        cameraUpdates,cameraBounds,sourceUpdates,warnings,frame,advanceTimers,respond,flush,acknowledge,
        select,release,animateUntil, now:()=>now};
}

function hotel(id, distanceKm, fields = {}) {
    return {id, propertyName:`Hotel ${id}`,propertyType:"HOTEL",availabilityStatus:"AVAILABLE",
        dailyStayAvailable:true,hourlyStayAvailable:true,longitude:0,
        latitude:distanceKm*1000/6371008.8*180/Math.PI,
        address:"Test address",city:"Test city",state:"Test state",...fields};
}

module.exports = {createHarness, hotel, Element};
