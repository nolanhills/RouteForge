const SOURCE = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";
const OSM_ATTRIBUTION = '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap contributors</a>';
const INITIAL_VIEW = [40.3267, -78.9220];
const INITIAL_ZOOM = 12;

export class PlannerMap {
    constructor(element, {onStop, onDriver, onUnavailable, trackResize = true}) {
        this.onStop = onStop;
        this.onDriver = onDriver;
        this.onUnavailable = onUnavailable;
        this.markers = new Map();
        this.viewRevision = 0;
        const leaflet = window.L;
        if (!leaflet) {
            onUnavailable("Reload to try the map again. You can still use the delivery list.");
            return;
        }
        this.leaflet = leaflet;
        this.map = leaflet.map(element, {zoomControl: false, trackResize});
        this.reset();
        this.map.on("movestart", () => { this.viewRevision++; });
        this.map.attributionControl.setPrefix(false);
        leaflet.control.zoom({position: "topright"}).addTo(this.map);
        let tileLoaded = false;
        const tiles = leaflet.tileLayer(SOURCE, {attribution: OSM_ATTRIBUTION, maxZoom: 19});
        tiles.on("tileload", () => {
            tileLoaded = true;
            this.onUnavailable("");
        });
        tiles.on("loading", () => { tileLoaded = false; });
        tiles.on("load", () => {
            if (!tileLoaded && !element.querySelector(".leaflet-tile-loaded")) {
                this.onUnavailable("Street tiles are unavailable. Confirmed points and available routes can still be displayed.");
            }
        });
        tiles.addTo(this.map);
        this.layers = leaflet.layerGroup().addTo(this.map);
        if (trackResize) new ResizeObserver(() => this.map.invalidateSize()).observe(element);
    }

    get ready() {
        return Boolean(this.map);
    }

    attribution(text) {
        if (!this.map) return;
        if (this.providerAttribution) this.map.attributionControl.removeAttribution(this.providerAttribution);
        if (!text) {
            this.providerAttribution = "";
            return;
        }
        const node = document.createElement("span");
        node.textContent = text;
        this.providerAttribution = node.innerHTML;
        this.map.attributionControl.addAttribution(this.providerAttribution);
    }

    render({depot, stops, routes, selectedDriver, selectedStop}) {
        if (!this.map) return;
        this.layers.clearLayers();
        this.markers.clear();
        this.positions = {all: [], byDriver: new Map()};
        const depotPosition = depot ? [point(depot)] : [];
        this.positions.all.push(...depotPosition);
        // Draw the selected route on top while dimming other routes.
        const sortedRoutes = [...routes].sort((a, b) => Number(a.driverId === selectedDriver) - Number(b.driverId === selectedDriver));
        for (const route of sortedRoutes) {
            if (route.coordinates.length < 2) continue;
            const positions = route.coordinates.map(point);
            this.positions.all.push(...positions);
            const driverPositions = this.positions.byDriver.get(route.driverId) || [...depotPosition];
            this.positions.byDriver.set(route.driverId, [...driverPositions, ...positions]);
            const active = !selectedDriver || selectedDriver === route.driverId;
            this.leaflet.polyline(positions, {
                color: "#fff", weight: active ? 8 : 6, opacity: active ? .84 : .64, interactive: false
            }).addTo(this.layers);
            this.leaflet.polyline(positions, {
                className: route.completed ? "driver-route dispatch-completed-route" : "driver-route",
                color: route.color, weight: active ? 4.5 : 3, opacity: route.completed ? .52 : active ? .96 : .37
            }).addTo(this.layers).on("click", () => this.onDriver(route.driverId));
        }
        for (const stop of stops) {
            const selected = selectedStop === stop.id;
            const muted = Boolean(selectedDriver && selectedDriver !== stop.driverId);
            const position = point(stop.location);
            this.positions.all.push(position);
            if (stop.driverId) {
                const driverPositions = this.positions.byDriver.get(stop.driverId) || [...depotPosition];
                driverPositions.push(position);
                this.positions.byDriver.set(stop.driverId, driverPositions);
            }
            const marker = this.marker(stop.location, stop.label ?? String(stop.number), stop.color, {
                selected, muted, depot: false,
                title: stop.markerTitle ?? (stop.driverName ? stop.driverName + " · Stop " + stop.number + " · " + stop.title
                    : "Stop " + stop.number + " · " + stop.title),
                description: stop.location.address
            });
            this.markers.set(stop.id, marker);
            marker.on("click", () => this.onStop(stop.id));
        }
        if (depot) {
            this.marker(depot, "D", "#182d4d", {
                depot: true, title: "Depot", description: depot.address
            });
        }
    }

    marker(location, label, color, {selected = false, muted = false, depot, title, description}) {
        const pin = document.createElement("span");
        pin.className = "map-pin";
        pin.classList.toggle("is-selected", selected);
        pin.classList.toggle("is-muted", muted);
        pin.style.setProperty("--route-color", color);
        pin.textContent = label;
        const icon = this.leaflet.divIcon({
            html: pin,
            className: depot ? "map-depot-marker" : "map-stop-marker",
            iconSize: [28, 28],
            iconAnchor: [14, 14],
            popupAnchor: [0, -12]
        });
        const popup = document.createElement("div");
        popup.className = "map-popup";
        const heading = document.createElement("strong");
        heading.textContent = title;
        const address = document.createElement("small");
        address.textContent = description;
        popup.append(heading, address);
        return this.leaflet.marker(point(location), {icon, title, alt: title, zIndexOffset: selected || depot ? 100 : 0})
            .bindPopup(popup).addTo(this.layers);
    }

    fit(driverId = null) {
        const positions = (driverId && this.positions?.byDriver.get(driverId)) || this.positions?.all;
        this.fitPositions(positions);
    }

    centerOnDepot(depot) {
        this.fitPositions([point(depot)]);
    }

    fitPositions(positions) {
        if (!this.map || !positions?.length) return;
        this.map.invalidateSize();
        this.map.fitBounds(positions, {padding: [38, 40], maxZoom: 16, animate: false});
    }

    focusStop(id, focusMarker = false) {
        const marker = this.markers.get(id);
        if (!marker) return;
        marker.openPopup();
        if (focusMarker) marker.getElement()?.focus({preventScroll: true});
    }

    reset() {
        this.map?.setView(INITIAL_VIEW, INITIAL_ZOOM, {animate: false});
    }
}

function point(location) {
    return [location.latitude, location.longitude];
}
