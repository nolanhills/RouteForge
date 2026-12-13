const $ = id => document.getElementById(id);
const DRIVER_COLORS = ["#2258c4", "#087b6e", "#a93d19", "#7240b3"];
export const colorOf = index => DRIVER_COLORS[index % DRIVER_COLORS.length];

const TRANSIENT_TOAST_DURATION = 5000;
const ICONS = {
    map: '<path d="M3 6l6-3 6 3 6-3v15l-6 3-6-3-6 3zM9 3v15m6-12v15"/>',
    clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
    folder: '<path d="M3 7h7l2 2h9v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7zM3 7V5h7l2 2h7"/>',
    plus: '<path d="M12 5v14M5 12h14"/>',
    close: '<path d="m6 6 12 12M18 6 6 18"/>',
    info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8v.1"/>',
    success: '<circle cx="12" cy="12" r="9"/><path d="m8 12 2.5 2.5L16 9"/>',
    error: '<circle cx="12" cy="12" r="9"/><path d="M12 7v6m0 3v.1"/>',
    sliders: '<path d="M4 7h16M4 12h16M4 17h16"/><path d="M8 5v4m8 1v4m-6 1v4"/>',
    chart: '<path d="M4 4v16h16M8 15v2m4-6v6m4-10v10"/>',
    depot: '<path d="M3 10 12 4l9 6v10H3zM8 20v-7h8v7m-5-4h2"/>',
    pin: '<path d="M19 10c0 5-7 10-7 10s-7-5-7-10a7 7 0 1 1 14 0z"/><circle cx="12" cy="10" r="2"/>',
    truck: '<path d="M3 6h11v11H3zM14 9h4l3 4v4h-7"/><circle cx="7" cy="17" r="2"/><circle cx="17" cy="17" r="2"/>',
    route: '<circle cx="6" cy="18" r="2.3"/><path d="M6 15.7V11a2 2 0 0 1 2-2h5.5A2.5 2.5 0 0 0 16 6.5V4m-3 3 3-3 3 3"/>',
    arrow: '<path d="M5 12h14m-5-5 5 5-5 5"/>',
    save: '<path d="M4 4h13l3 3v13H4zM8 4v6h8V4m-8 16v-6h8v6"/>',
    focus: '<path d="M9 4H4v5m11-5h5v5M4 15v5h5m11-5v5h-5"/><circle cx="12" cy="12" r="2"/>',
    search: '<circle cx="10.5" cy="10.5" r="5.5"/><path d="m15 15 4 4"/>',
    edit: '<path d="m5 15-1 5 5-1 11-11-4-4zM14 6l4 4"/>',
    remove: '<path d="M5 7h14M9 7V4h6v3m2 0-1 13H8L7 7m4 4v5m2-5v5"/>',
    chevron: '<path d="m6 9 6 6 6-6"/>',
    play: '<path d="m9 5 11 7-11 7z"/>',
    pause: '<path d="M9 5v14m6-14v14"/>',
    reset: '<path d="M4 11a8 8 0 1 1 2 6M4 6v5h5"/>'
};

export function node(tag, className, ...children) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    element.append(...children);
    return element;
}

function fillIcon(element, iconName) {
    element.innerHTML = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">'
        + (ICONS[iconName] || "") + "</svg>";
}

export function fillIcons() {
    for (const element of document.querySelectorAll("[data-icon]")) fillIcon(element, element.dataset.icon);
}

export function icon(name) {
    const element = node("span");
    element.dataset.icon = name;
    element.setAttribute("aria-hidden", "true");
    fillIcon(element, name);
    return element;
}

export function button(className, title, action, ...children) {
    const element = node("button", className, ...children);
    element.type = "button";
    if (title) {
        element.title = title;
        element.setAttribute("aria-label", title);
    }
    element.addEventListener("click", action);
    return element;
}

let dismissTransient;

export function notify(message = "", kind = "info") {
    const stack = $("toast-stack");
    const isError = kind === "error";
    const announcement = $(isError ? "toast-alert" : "toast-status");
    if (isError) {
        if ([...stack.querySelectorAll('[data-kind="error"] .toast-text')].some(text => text.textContent === message)) return;
    } else {
        dismissTransient?.();
    }
    if (!message) return;

    const mark = icon(kind === "warning" ? "error" : kind);
    mark.className = "toast-mark";
    const text = node("p", "toast-text", message);
    let timer;
    const remove = () => {
        clearTimeout(timer);
        toast.remove();
        if (announcement.textContent === message) announcement.textContent = "";
        if (!isError) dismissTransient = null;
    };
    const dismiss = button("icon-button", isError ? "Dismiss error notification" : "Dismiss notification", remove, icon("close"));
    const toast = node("div", "toast", mark, text, dismiss);
    toast.dataset.kind = kind;
    if (isError) {
        stack.prepend(toast);
    } else {
        dismissTransient = remove;
        stack.append(toast);
    }
    announcement.textContent = message;
    if (kind === "success" || kind === "warning") {
        timer = setTimeout(() => {
            if (document.activeElement === dismiss) {
                dismiss.addEventListener("blur", remove, {once: true});
            } else {
                remove();
            }
        }, TRANSIENT_TOAST_DURATION);
    }
}
