const POLL_MILLIS = 250;
const RETRY_MILLIS = 1500;

export class DispatchSession {
    constructor({
        request, onLoad, onSnapshot, onBusy, onError,
        schedule = (callback, delay) => setTimeout(callback, delay), cancel = timer => clearTimeout(timer)
    }) {
        Object.assign(this, {request, onLoad, onSnapshot, onBusy, onError, schedule, cancel});
        this.id = null;
        this.snapshot = null;
        this.busy = false;
        this.revision = 0;
    }

    async load(planId) {
        if (this.busy) return;
        const revision = this.begin();
        try {
            const loaded = await this.request("/simulations", {method: "POST", payload: {planId}});
            if (revision !== this.revision) {
                this.release(loaded.id);
                return;
            }
            this.release(this.id);
            this.id = loaded.id;
            this.onLoad(loaded.scenario, loaded.attribution);
            this.apply(loaded.snapshot);
            return true;
        } catch (error) {
            if (revision === this.revision) this.onError(error);
        } finally {
            this.end(revision);
        }
    }

    async command(command, options = {}) {
        return this.submit("/commands", {command, ...options}, snapshot => {
            this.apply(snapshot);
            return true;
        });
    }

    async previewIntervention(change, onError) {
        if (!["PAUSED", "INTERVENTION_REQUIRED"].includes(this.snapshot?.status)) return;
        return this.submit("/interventions/preview", {...change, revision: this.snapshot.revision}, preview => preview, onError);
    }

    async finishIntervention(action, preview, onError) {
        return this.submit("/interventions/" + action, {previewId: preview.id, revision: preview.revision}, snapshot => {
            this.apply(snapshot);
            return true;
        }, onError);
    }

    async submit(path, payload, accept, onError) {
        if (this.busy || !this.id) return;
        const revision = this.begin();
        let resync = false;
        try {
            const result = await this.request(this.path + path, {method: "POST", payload});
            if (revision === this.revision) return accept(result);
        } catch (error) {
            if (revision === this.revision) {
                if (onError && error.status !== 404) onError(error);
                else this.handleError(error);
                resync = Boolean(this.id) && (!onError || error.status === 409);
            }
        } finally {
            this.end(revision, resync);
        }
    }

    get path() {
        return "/simulations/" + encodeURIComponent(this.id);
    }

    begin() {
        this.stopPolling();
        this.busy = true;
        this.onBusy();
        return ++this.revision;
    }

    end(revision, resync = false) {
        if (revision !== this.revision) return;
        this.busy = false;
        this.onBusy();
        if (resync) this.poll();
        else this.queuePoll();
    }

    apply(snapshot) {
        const previous = this.snapshot;
        this.snapshot = snapshot;
        this.onSnapshot(snapshot, previous);
    }

    queuePoll(delay = POLL_MILLIS) {
        if (this.snapshot?.status === "RUNNING") {
            this.timer = this.schedule(() => {
                this.timer = undefined;
                this.poll();
            }, delay);
        }
    }

    async poll() {
        const controller = new AbortController();
        const revision = this.revision;
        this.pollRequest = controller;
        let nextDelay = POLL_MILLIS;
        try {
            const snapshot = await this.request(this.path, {signal: controller.signal});
            if (revision === this.revision) this.apply(snapshot);
        } catch (error) {
            if (revision === this.revision) {
                this.handleError(error);
                nextDelay = RETRY_MILLIS;
            }
        } finally {
            if (revision === this.revision) {
                this.pollRequest = undefined;
                this.queuePoll(nextDelay);
            }
        }
    }

    handleError(error) {
        if (error.status === 404) {
            this.clear();
            this.onError(new Error("This simulation is no longer available. Load the optimized plan again."));
        } else {
            this.onError(error);
        }
    }

    stopPolling() {
        if (this.timer !== undefined) this.cancel(this.timer);
        this.timer = undefined;
        this.pollRequest?.abort();
        this.pollRequest = undefined;
    }

    clear(render = true) {
        ++this.revision;
        this.stopPolling();
        this.release(this.id);
        this.id = null;
        this.busy = false;
        if (render) {
            this.onLoad(null);
            this.apply(null);
            this.onBusy();
        } else {
            this.snapshot = null;
        }
    }

    release(id) {
        if (id) this.request("/simulations/" + encodeURIComponent(id), {method: "DELETE", keepalive: true}).catch(() => {});
    }
}
