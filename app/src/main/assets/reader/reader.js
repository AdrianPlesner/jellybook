'use strict';

/*
 * Jellybook's EPUB reader. The app serves the book's files from this page's own origin and drives the reader through the
 * `jb` object; the reader reports back through the `JellybookBridge` interface the app adds to the web view.
 *
 * Two layouts:
 *  - scroll: every chapter of the book, one after the other, in a single scrolling page.
 *  - paged:  one chapter at a time, laid out in screen-wide CSS columns; a page turn moves one column sideways, and
 *            turning past either end of a chapter loads its neighbour.
 *
 * A position is a chapter index plus how far into that chapter (0..1). The reader reports where the visible part starts
 * and where it ends, so the app can both restore the spot and tell when the last page has been seen.
 */
(function () {
    const bridge = window.JellybookBridge;
    const root = document.documentElement;
    const viewport = document.getElementById('jb-viewport');
    const book = document.getElementById('jb-book');
    const settingsStyle = document.getElementById('jb-settings');
    const publisherAnchor = document.getElementById('jb-publisher-styles');
    const ORIGIN = window.location.origin;
    const REMOVED_TAGS = new Set(['script', 'iframe', 'object', 'embed', 'frame', 'frameset', 'base', 'meta', 'link', 'noscript', 'applet', 'form']);
    const URL_ATTRIBUTES = new Set(['src', 'href', 'xlink:href', 'poster', 'data']);
    const IMAGE_WAIT_MS = 2000;

    let spine = [];
    let mode = 'paged';
    let settings = null;
    let current = 0;
    let page = 0;
    let pageCount = 1;
    let busy = false;
    let reportTimer = 0;
    const chapterText = new Map();
    const addedStyles = new Set();

    function log(message) {
        if (bridge && bridge.log) bridge.log(String(message));
    }

    function clamp(value, low, high) {
        return Math.min(high, Math.max(low, value));
    }

    function chapterUrl(index) {
        return ORIGIN + '/' + spine[index].split('/').map(encodeURIComponent).join('/');
    }

    function spineIndexOfUrl(url) {
        if (url.origin !== ORIGIN) return -1;
        let path;
        try {
            path = decodeURIComponent(url.pathname).replace(/^\/+/, '');
        } catch (e) {
            path = url.pathname.replace(/^\/+/, '');
        }
        return spine.indexOf(path);
    }

    // ---- Loading chapters ----------------------------------------------------------------------------------------------

    async function fetchChapter(index) {
        if (chapterText.has(index)) return chapterText.get(index);
        const response = await fetch(chapterUrl(index));
        if (!response.ok) throw new Error('Chapter ' + spine[index] + ' failed to load: HTTP ' + response.status);
        const text = await response.text();
        chapterText.set(index, text);
        return text;
    }

    function prefetch(index) {
        if (index >= 0 && index < spine.length && !chapterText.has(index)) fetchChapter(index).catch(() => {
        });
    }

    function addStylesheet(href) {
        if (addedStyles.has(href)) return;
        addedStyles.add(href);
        const link = document.createElement('link');
        link.rel = 'stylesheet';
        link.href = href;
        document.head.insertBefore(link, publisherAnchor);
    }

    function absolutizeCss(text, baseUrl) {
        return text.replace(/url\(\s*(['"]?)([^'")]+)\1\s*\)/g, (match, quote, target) => {
            if (/^(data|blob):/i.test(target)) return match;
            try {
                return 'url("' + new URL(target, baseUrl).href + '")';
            } catch (e) {
                return match;
            }
        });
    }

    function addInlineStyle(text, baseUrl) {
        const css = absolutizeCss(text, baseUrl);
        const key = 'inline:' + css;
        if (addedStyles.has(key)) return;
        addedStyles.add(key);
        const style = document.createElement('style');
        style.textContent = css;
        document.head.insertBefore(style, publisherAnchor);
    }

    function parseChapter(text) {
        let doc = new DOMParser().parseFromString(text, 'application/xhtml+xml');
        if (doc.getElementsByTagName('parsererror').length > 0 || !doc.body) {
            doc = new DOMParser().parseFromString(text, 'text/html');
        }
        return doc;
    }

    /** Takes out anything that could run code or leave the book, and makes every link absolute against its chapter. */
    function prepare(container, baseUrl, lazyImages) {
        for (const element of Array.from(container.querySelectorAll('*'))) {
            const tag = (element.localName || '').toLowerCase();
            if (tag === 'style') {
                addInlineStyle(element.textContent || '', baseUrl);
                element.remove();
                continue;
            }
            if (REMOVED_TAGS.has(tag)) {
                element.remove();
                continue;
            }
            for (const attribute of Array.from(element.attributes)) {
                const name = attribute.name.toLowerCase();
                if (name.startsWith('on') || name === 'srcset') {
                    element.removeAttribute(attribute.name);
                } else if (name === 'style') {
                    attribute.value = absolutizeCss(attribute.value, baseUrl);
                } else if (URL_ATTRIBUTES.has(name)) {
                    const value = attribute.value.trim();
                    if (/^javascript:/i.test(value)) {
                        element.removeAttribute(attribute.name);
                        continue;
                    }
                    if (value.startsWith('#') && tag === 'a') {
                        element.setAttribute('data-jb-href', baseUrl + value);
                        attribute.value = '#';
                        continue;
                    }
                    let resolved;
                    try {
                        resolved = new URL(value, baseUrl);
                    } catch (e) {
                        element.removeAttribute(attribute.name);
                        continue;
                    }
                    if (tag === 'a' || (tag === 'area')) {
                        element.setAttribute('data-jb-href', resolved.href);
                        attribute.value = '#';
                    } else {
                        attribute.value = resolved.href;
                    }
                }
            }
            if (tag === 'img') {
                element.setAttribute('decoding', 'async');
                if (lazyImages) element.setAttribute('loading', 'lazy');
            }
        }
    }

    async function buildChapter(index, lazyImages) {
        const text = await fetchChapter(index);
        const doc = parseChapter(text);
        const baseUrl = chapterUrl(index);
        for (const link of Array.from(doc.querySelectorAll('link'))) {
            const rel = (link.getAttribute('rel') || '').toLowerCase();
            const href = link.getAttribute('href');
            if (rel.split(/\s+/).includes('stylesheet') && href) {
                try {
                    addStylesheet(new URL(href, baseUrl).href);
                } catch (e) {
                    // A broken stylesheet link is not worth failing the chapter for.
                }
            }
        }
        for (const style of Array.from(doc.querySelectorAll('head style'))) {
            addInlineStyle(style.textContent || '', baseUrl);
        }
        const section = document.createElement('div');
        section.className = 'jb-chapter';
        section.dataset.index = String(index);
        const body = doc.body || doc.documentElement;
        for (const child of Array.from(body.childNodes)) {
            section.appendChild(document.importNode(child, true));
        }
        prepare(section, baseUrl, lazyImages);
        return section;
    }

    function waitForImages(container) {
        const pending = Array.from(container.querySelectorAll('img')).filter((img) => !img.complete);
        if (pending.length === 0) return Promise.resolve();
        const loads = pending.map((img) => new Promise((resolve) => {
            img.addEventListener('load', resolve, {once: true});
            img.addEventListener('error', resolve, {once: true});
        }));
        return Promise.race([Promise.all(loads), new Promise((resolve) => setTimeout(resolve, IMAGE_WAIT_MS))]);
    }

    function nextFrame() {
        return new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    }

    async function settle(container) {
        await waitForImages(container);
        if (document.fonts && document.fonts.ready) await document.fonts.ready;
        await nextFrame();
    }

    // ---- Layout ---------------------------------------------------------------------------------------------------------

    function settingsCss(s) {
        const family = s.fontFamily ? `font-family: ${s.fontFamily} !important;` : '';
        const imageFilter = s.dimImages ? 'filter: brightness(0.55) !important;' : '';
        const pageHeight = window.innerHeight - s.topPx - s.bottomPx;
        return `
html, body { background: ${s.backgroundColor} !important; color-scheme: ${s.darkBackground ? 'dark' : 'light'}; }
#jb-book {
    color: ${s.textColor} !important;
    font-size: ${s.fontSizePx}px !important;
    line-height: ${s.lineHeight} !important;
    ${family}
    padding: ${s.topPx}px ${s.marginPx}px ${s.bottomPx}px ${s.marginPx}px !important;
}
#jb-book * {
    color: inherit !important;
    background-color: transparent !important;
    background-image: none !important;
    border-color: ${s.ruleColor} !important;
    text-shadow: none !important;
    -webkit-text-fill-color: currentColor !important;
}
#jb-book a, #jb-book a * { color: ${s.linkColor} !important; text-decoration: underline !important; }
#jb-book p, #jb-book li, #jb-book blockquote, #jb-book dd, #jb-book dt, #jb-book td, #jb-book th, #jb-book figcaption {
    font-size: 1em !important;
    line-height: inherit !important;
}
${s.fontFamily ? '#jb-book *:not(code):not(pre):not(kbd):not(samp):not(tt) { font-family: inherit !important; }' : ''}
#jb-book img, #jb-book svg, #jb-book video { ${imageFilter} }
html.jb-paged #jb-book img, html.jb-paged #jb-book svg, html.jb-paged #jb-book video { max-height: ${pageHeight}px !important; }
::selection { background: ${s.selectionColor} !important; }
`;
    }

    function applyLayout() {
        root.classList.toggle('jb-paged', mode === 'paged');
        root.classList.toggle('jb-scroll', mode === 'scroll');
        settingsStyle.textContent = settingsCss(settings);
        if (mode === 'paged') {
            const width = window.innerWidth;
            const height = window.innerHeight;
            const margin = settings.marginPx;
            book.style.width = width + 'px';
            book.style.height = height + 'px';
            book.style.columnWidth = (width - 2 * margin) + 'px';
            book.style.columnGap = (2 * margin) + 'px';
        } else {
            book.style.width = '';
            book.style.height = '';
            book.style.columnWidth = '';
            book.style.columnGap = '';
            book.style.transform = '';
        }
    }

    function measurePages() {
        const width = window.innerWidth;
        pageCount = Math.max(1, Math.round(book.scrollWidth / width));
    }

    function showPage(index) {
        page = clamp(index, 0, pageCount - 1);
        book.style.transform = 'translateX(' + (-page * window.innerWidth) + 'px)';
    }

    function pageOfElement(element) {
        const offset = element.getBoundingClientRect().left - book.getBoundingClientRect().left;
        return clamp(Math.floor((offset + 1) / window.innerWidth), 0, pageCount - 1);
    }

    function findInChapter(section, fragment) {
        if (!fragment) return null;
        let id = fragment;
        try {
            id = decodeURIComponent(fragment);
        } catch (e) {
            // Keep the raw fragment.
        }
        for (const element of section.querySelectorAll('[id], a[name]')) {
            if (element.id === id || element.getAttribute('name') === id) return element;
        }
        return null;
    }

    function chapterSections() {
        return Array.from(book.children);
    }

    function documentTop(element) {
        return element.getBoundingClientRect().top + window.scrollY;
    }

    // ---- Positions ------------------------------------------------------------------------------------------------------

    function currentLocation() {
        if (mode === 'paged') {
            return {
                index: current,
                progression: page / pageCount,
                endIndex: current,
                endProgression: (page + 1) / pageCount,
            };
        }
        const sections = chapterSections();
        if (sections.length === 0) return {index: 0, progression: 0, endIndex: 0, endProgression: 0};
        const at = (y) => {
            let found = sections[0];
            for (const section of sections) {
                if (documentTop(section) <= y) found = section;
                else break;
            }
            const top = documentTop(found);
            const height = Math.max(1, found.offsetHeight);
            return [Number(found.dataset.index), clamp((y - top) / height, 0, 1)];
        };
        const viewTop = window.scrollY + settings.topPx;
        const viewBottom = window.scrollY + window.innerHeight - settings.bottomPx;
        const start = at(viewTop);
        let end = at(viewBottom);
        if (window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 2) {
            end = [spine.length - 1, 1];
        }
        return {index: start[0], progression: start[1], endIndex: end[0], endProgression: end[1]};
    }

    function report() {
        clearTimeout(reportTimer);
        reportTimer = 0;
        bridge.onLocation(JSON.stringify(currentLocation()));
    }

    function reportSoon() {
        clearTimeout(reportTimer);
        reportTimer = setTimeout(report, 250);
    }

    // ---- Navigation -----------------------------------------------------------------------------------------------------

    async function renderChapter(index) {
        const section = await buildChapter(index, false);
        book.replaceChildren(section);
        current = index;
        page = 0;
        book.style.transform = 'translateX(0px)';
        await settle(section);
        measurePages();
        prefetch(index + 1);
        prefetch(index - 1);
        return section;
    }

    async function renderAll() {
        const sections = await Promise.all(spine.map((_, index) => buildChapter(index, true)));
        book.replaceChildren(...sections);
        await nextFrame();
    }

    async function goTo(index, progression, fragment) {
        index = clamp(index | 0, 0, spine.length - 1);
        if (mode === 'paged') {
            const section = index === current && book.firstElementChild ? book.firstElementChild : await renderChapter(index);
            const target = findInChapter(section, fragment);
            showPage(target ? pageOfElement(target) : Math.floor(clamp(progression || 0, 0, 1) * pageCount + 1e-4));
        } else {
            const section = chapterSections()[index];
            if (!section) return;
            const target = findInChapter(section, fragment);
            const y = target
                ? documentTop(target) - settings.topPx
                : documentTop(section) + clamp(progression || 0, 0, 1) * section.offsetHeight - settings.topPx;
            window.scrollTo(0, Math.max(0, y));
        }
    }

    async function next() {
        if (busy) return;
        if (mode === 'scroll') {
            window.scrollBy(0, window.innerHeight - settings.topPx - settings.bottomPx - settings.fontSizePx * settings.lineHeight);
            return;
        }
        if (page < pageCount - 1) {
            showPage(page + 1);
            report();
        } else if (current < spine.length - 1) {
            busy = true;
            try {
                await renderChapter(current + 1);
                showPage(0);
            } finally {
                busy = false;
            }
            report();
        }
    }

    async function prev() {
        if (busy) return;
        if (mode === 'scroll') {
            window.scrollBy(0, -(window.innerHeight - settings.topPx - settings.bottomPx - settings.fontSizePx * settings.lineHeight));
            return;
        }
        if (page > 0) {
            showPage(page - 1);
            report();
        } else if (current > 0) {
            busy = true;
            try {
                await renderChapter(current - 1);
                showPage(pageCount - 1);
            } finally {
                busy = false;
            }
            report();
        }
    }

    async function rebuild(position) {
        busy = true;
        book.classList.remove('jb-ready');
        try {
            applyLayout();
            if (mode === 'scroll') {
                await renderAll();
            } else {
                book.replaceChildren();
                current = -1;
            }
            await goTo(position.index, position.progression, position.fragment);
        } finally {
            busy = false;
            book.classList.add('jb-ready');
        }
        report();
    }

    // ---- Input ----------------------------------------------------------------------------------------------------------

    function handleLink(anchor) {
        const href = anchor.getAttribute('data-jb-href');
        if (!href) return;
        let url;
        try {
            url = new URL(href);
        } catch (e) {
            return;
        }
        const index = spineIndexOfUrl(url);
        if (index < 0) return;
        const fragment = url.hash ? url.hash.substring(1) : null;
        busy = true;
        goTo(index, 0, fragment).finally(() => {
            busy = false;
            report();
        });
    }

    document.addEventListener('click', (event) => {
        const anchor = event.target.closest ? event.target.closest('a') : null;
        if (anchor) {
            event.preventDefault();
            handleLink(anchor);
            return;
        }
        const selection = window.getSelection();
        if (selection && !selection.isCollapsed) return;
        const x = event.clientX / window.innerWidth;
        bridge.onTap(x < 0.3 ? 'left' : x > 0.7 ? 'right' : 'center');
    }, true);

    let touchStart = null;
    document.addEventListener('touchstart', (event) => {
        if (mode !== 'paged' || event.touches.length !== 1) {
            touchStart = null;
            return;
        }
        touchStart = {x: event.touches[0].clientX, y: event.touches[0].clientY};
    }, {passive: true});

    document.addEventListener('touchend', (event) => {
        if (mode !== 'paged' || !touchStart || event.changedTouches.length === 0) return;
        const dx = event.changedTouches[0].clientX - touchStart.x;
        const dy = event.changedTouches[0].clientY - touchStart.y;
        touchStart = null;
        if (Math.abs(dx) > 40 && Math.abs(dx) > Math.abs(dy) * 1.5) {
            bridge.onSwipe(dx < 0 ? 'left' : 'right');
        }
    }, {passive: true});

    window.addEventListener('scroll', () => {
        if (mode === 'scroll' && !busy) reportSoon();
    }, {passive: true});

    window.addEventListener('resize', () => {
        if (!settings || busy) return;
        const position = currentLocation();
        rebuild({index: position.index, progression: position.progression, fragment: null});
    });

    // ---- API for the app ------------------------------------------------------------------------------------------------

    window.jb = {
        init(config) {
            spine = config.spine;
            settings = config.settings;
            mode = config.scroll ? 'scroll' : 'paged';
            rebuild(config.start || {index: 0, progression: 0})
                .then(() => bridge.onReady())
                .catch((error) => bridge.onError(String(error && error.stack || error)));
        },
        applySettings(newSettings, scroll) {
            if (!settings) return;
            const position = currentLocation();
            settings = newSettings;
            mode = scroll ? 'scroll' : 'paged';
            rebuild({index: position.index, progression: position.progression, fragment: null})
                .catch((error) => bridge.onError(String(error && error.stack || error)));
        },
        goTo(index, progression, fragment) {
            if (busy) return;
            busy = true;
            goTo(index, progression, fragment)
                .catch((error) => log(error))
                .finally(() => {
                    busy = false;
                    report();
                });
        },
        next() {
            next().catch((error) => log(error));
        },
        prev() {
            prev().catch((error) => log(error));
        },
    };
})();
