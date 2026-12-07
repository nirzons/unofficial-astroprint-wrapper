(function() {
    // Only run in top-level AstroPrint frames (never inside same-origin iframes)
    if (window !== window.top) {
        return;
    }
    if (!/(^|\.)astroprint\.com$/i.test(window.location.hostname || '')) {
        return;
    }

    var STYLE_ID = 'mobile-override-css';
    var VIEWPORT_CONTENT = 'width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes';
    var CSS_TEXT = __ASTRO_MOBILE_CSS__;
    var currentTheme = __ASTRO_MOBILE_THEME__;

    var lastViewportWidth = window.innerWidth || (document.documentElement && document.documentElement.clientWidth) || 0;
    var lastModalOpenState = null;
    var lastTouchSuppress = null;
    var lastRouteSignature = '';
    var lastScrollY = window.scrollY || 0;
    var lastScrollEmitTs = 0;
    var headObserver = null;
    var clampRafId = null;
    var applyTimer = null;
    var matchedUploadTrigger = null;
    var discoveredStorageText = '';
    var discoveredCapturesUrl = '';
    var lastStorageScanRoute = '';
    var checkedSurfaceNodes = (typeof WeakSet === 'function') ? new WeakSet() : null;

    function postNativeMessage(payload) {
        try {
            if (window.AstroMobileChannel && typeof window.AstroMobileChannel.postMessage === 'function') {
                window.AstroMobileChannel.postMessage(JSON.stringify(payload));
            }
        } catch (_e) {
            // Ignore when WebMessageListener is unavailable
        }
    }

    function normalizedPathname() {
        return (window.location.pathname || '/').toLowerCase();
    }

    function isAuthPage() {
        var path = normalizedPathname();
        var authPrefixes = [
            '/login', '/account/login', '/account/forgot', '/account/reset',
            '/account/register', '/account/signup', '/signup', '/register',
            '/auth', '/oauth'
        ];
        for (var i = 0; i < authPrefixes.length; i++) {
            var p = authPrefixes[i];
            if (path === p || path.indexOf(p + '/') === 0) {
                return true;
            }
        }
        if (document.querySelector('#login-container input[type="password"]')) {
            return true;
        }
        return false;
    }

    function applyCockpitAttributes() {
        var root = document.documentElement;
        if (!root) return;
        var auth = isAuthPage();
        if (auth) {
            root.removeAttribute('data-ap-cockpit');
        } else {
            root.setAttribute('data-ap-cockpit', '1');
            root.setAttribute('data-ap-theme', currentTheme);
        }
        if (document.body) {
            var path = normalizedPathname();
            document.body.classList.toggle('ap-route-library', path === '/files' || path.indexOf('/files/') === 0);
            document.body.classList.toggle('ap-route-monitor', path === '/connected' || path.indexOf('/connected/') === 0);
        }
    }

    function ensureViewport() {
        var head = document.head || document.getElementsByTagName('head')[0];
        if (!head) return false;
        var existing = document.querySelectorAll('meta[name="viewport"]');
        if (existing.length > 0) {
            var primary = existing[0];
            if (primary.getAttribute('content') !== VIEWPORT_CONTENT) {
                primary.setAttribute('content', VIEWPORT_CONTENT);
            }
            for (var i = 1; i < existing.length; i++) {
                if (existing[i].parentNode) {
                    existing[i].parentNode.removeChild(existing[i]);
                }
            }
        } else {
            var meta = document.createElement('meta');
            meta.name = 'viewport';
            meta.content = VIEWPORT_CONTENT;
            head.insertBefore(meta, head.firstChild);
        }
        return true;
    }

    function ensureStyle(moveToEnd) {
        var head = document.head || document.getElementsByTagName('head')[0];
        if (!head) return false;
        var style = document.getElementById(STYLE_ID);
        if (!style) {
            style = document.createElement('style');
            style.id = STYLE_ID;
            style.type = 'text/css';
            style.textContent = CSS_TEXT;
            head.appendChild(style);
        } else {
            if (style.textContent !== CSS_TEXT) {
                style.textContent = CSS_TEXT;
            }
            if (moveToEnd && style.nextSibling !== null) {
                head.appendChild(style);
            }
        }
        return true;
    }

    function installEarlyHeadObserver() {
        applyCockpitAttributes();
        if (document.head) {
            ensureViewport();
            ensureStyle(false);
            return;
        }
        if (window.__astroHeadObserverInstalled || typeof MutationObserver === 'undefined') {
            return;
        }
        window.__astroHeadObserverInstalled = true;
        headObserver = new MutationObserver(function() {
            if (document.documentElement) {
                applyCockpitAttributes();
            }
            if (document.head) {
                ensureViewport();
                ensureStyle(false);
                if (headObserver) {
                    headObserver.disconnect();
                    headObserver = null;
                }
            }
        });
        headObserver.observe(document, { childList: true, subtree: true });
    }

    function hideAnnouncementBanners() {
        var topAnnouncement = document.getElementById('top-announcement');
        if (topAnnouncement && topAnnouncement.style.display !== 'none') {
            topAnnouncement.style.setProperty('display', 'none', 'important');
        }
        var banners = document.querySelectorAll('.announcement, .announcement-bar');
        for (var i = 0; i < banners.length; i++) {
            if (banners[i].style.display !== 'none') {
                banners[i].style.setProperty('display', 'none', 'important');
            }
        }
    }

    function isSafeToHideChrome(el) {
        if (!el || el === document.body || el === document.documentElement) return false;
        if (el.id === 'page-content' || el.id === 'app' || el.id === 'main') return false;
        if (el.querySelector('form, main, #page-content, canvas, table, video, iframe, input[type="password"]')) {
            return false;
        }
        // Never hide a container that holds SPA mount divs (e.g. #connected-devices, #printers-list)
        if (el.querySelector('div[id]:empty, section[id]:empty')) {
            return false;
        }
        var rect = el.getBoundingClientRect();
        var vh = window.innerHeight || document.documentElement.clientHeight || 800;
        if (rect.height > vh * 0.45) {
            return false;
        }
        return true;
    }

    function findInnermostMatch(root, predicate) {
        var current = root;
        var descended = true;
        while (descended) {
            // Stop before descending inside interactive leaf controls (keeps full button/link shell intact)
            if (current.tagName === 'A' || current.tagName === 'BUTTON') {
                break;
            }
            descended = false;
            var children = current.children;
            for (var i = 0; i < children.length; i++) {
                var child = children[i];
                if (predicate(child)) {
                    current = child;
                    descended = true;
                    break;
                }
            }
        }
        return current;
    }

    function extractAndHideWebChrome() {
        if (isAuthPage() || !document.body) return;

        var vw = window.innerWidth || document.documentElement.clientWidth || 360;
        var vh = window.innerHeight || document.documentElement.clientHeight || 800;
        var scrollY = window.scrollY || document.documentElement.scrollTop || 0;
        var path = normalizedPathname();

        // 1. Discover Print Captures link from nav/AstroCenter before hiding chrome
        if (!discoveredCapturesUrl) {
            var allLinks = document.querySelectorAll('nav a[href], header a[href], a[href]');
            for (var l = 0; l < allLinks.length; l++) {
                var a = allLinks[l];
                var linkText = (a.textContent || '').trim();
                if (/print\s*captures/i.test(linkText) && a.href && a.href.indexOf('https://') === 0) {
                    discoveredCapturesUrl = a.href;
                    break;
                }
            }
        }

        // 2. Extract storage quota text (e.g., "0.8 / 1 GB") once per route before hiding promo widgets
        var storageRouteKey = path + '|' + (window.location.hash || '');
        if (!discoveredStorageText || lastStorageScanRoute !== storageRouteKey) {
            var bodyText = document.body.textContent || '';
            var storageMatch = bodyText.match(/\b(\d+(?:\.\d+)?\s*\/\s*\d+(?:\.\d+)?\s*(?:GB|MB|TB))\b/i);
            if (storageMatch && storageMatch[1]) {
                discoveredStorageText = storageMatch[1].replace(/\s+/g, ' ').trim();
                lastStorageScanRoute = storageRouteKey;
            }
        }

        var toHide = [];

        // 3. Hide ONLY the top white AstroPrint logo / MENU navbar (must contain AstroPrint logo/brand)
        var topNavCandidates = document.querySelectorAll('header, .navbar, .top-bar, nav');
        for (var n = 0; n < topNavCandidates.length; n++) {
            var navEl = topNavCandidates[n];
            if (navEl.classList.contains('ap-hide-chrome')) continue;
            if (navEl.closest && navEl.closest('main, #page-content, #main, .card, .panel, .modal, .ap-monitor-card, .ap-lib-card, article')) {
                continue;
            }
            var hasBrandLogo = !!navEl.querySelector('img[src*="astroprint" i], a[href*="astroprint.com"], .navbar-brand, .logo');
            if (!hasBrandLogo) continue;
            var nRect = navEl.getBoundingClientRect();
            var nDocTop = nRect.top + scrollY;
            if (nRect.height > 0 && nRect.height <= 90 && nRect.width >= vw * 0.85 && nDocTop >= -10 && nDocTop < 100 && isSafeToHideChrome(navEl)) {
                toHide.push(navEl);
            }
        }

        // 4. Surgically hide the purple "AI Generator / Start creating" CTA everywhere
        //    Guards against user content/files named "AI Generator..." and hides the full button shell cleanly.
        var aiCandidates = document.querySelectorAll('a, button, div');
        for (var ai = 0; ai < aiCandidates.length; ai++) {
            var aiEl = aiCandidates[ai];
            if (aiEl.classList.contains('ap-hide-chrome')) continue;
            if (aiEl.closest && aiEl.closest('table, .card, .panel, .modal, article, .file-list, .files-list, .ap-lib-card, .ap-filelist-fix')) {
                continue;
            }
            var aiTxt = (aiEl.textContent || '').replace(/\s+/g, ' ').trim();
            if (aiTxt.length === 0 || aiTxt.length > 50) continue;
            if (aiTxt.indexOf('AI Generator') === -1) continue;

            var leafAi = findInnermostMatch(aiEl, function(node) {
                var t = (node.textContent || '').replace(/\s+/g, ' ').trim();
                return t.indexOf('AI Generator') !== -1 && t.length <= 50;
            });
            // Keep the enclosing <a>/<button> shell intact so "Start creating" / purple container isn't orphaned
            var interactiveParent = leafAi.closest && leafAi.closest('a, button');
            if (interactiveParent && interactiveParent !== leafAi) {
                var parentTxt = (interactiveParent.textContent || '').replace(/\s+/g, ' ').trim();
                if (parentTxt.length <= 55 && isSafeToHideChrome(interactiveParent)) {
                    leafAi = interactiveParent;
                }
            }
            var aiRect = leafAi.getBoundingClientRect();
            var aiDocTop = aiRect.top + scrollY;
            var looksLikePromo = aiDocTop <= 360 ||
                aiTxt.indexOf('Start creating') !== -1 ||
                ((leafAi.getAttribute('href') || '').toLowerCase().indexOf('ai') !== -1);
            if (looksLikePromo && aiRect.width > 0 && aiRect.width <= vw && aiRect.height > 0 && aiRect.height <= 110 && isSafeToHideChrome(leafAi)) {
                toHide.push(leafAi);
            }
        }

        // 4b. Hide ONLY small leaf "Basic Plan / Upgrade to Premium" promo blocks (never large page wrappers)
        var isAccountRoute = path === '/account' || path.indexOf('/account/') === 0;
        if (!isAccountRoute) {
            var promoLeafs = document.querySelectorAll('a, p, span, div');
            for (var p = 0; p < promoLeafs.length; p++) {
                var pel = promoLeafs[p];
                if (pel.classList.contains('ap-hide-chrome')) continue;
                if (pel.closest && pel.closest('.modal, .card, .panel, .ap-monitor-card, .ap-lib-card, article')) continue;
                var pTxt = (pel.textContent || '').replace(/\s+/g, ' ').trim();
                if (pTxt.length === 0 || pTxt.length > 65) continue;
                var isUpgradePromo = pTxt.indexOf('Upgrade to Premium') !== -1 ||
                    (pTxt.indexOf('Basic Plan') !== -1 && pTxt.indexOf('Upgrade') !== -1);
                if (!isUpgradePromo) continue;

                // Keep compact single-purpose wrapper (e.g. "Basic Plan Upgrade to Premium") intact
                var leafPromo = findInnermostMatch(pel, function(node) {
                    var t = (node.textContent || '').replace(/\s+/g, ' ').trim();
                    if (t.length === 0 || t.length > 65) return false;
                    var hasBasic = pTxt.indexOf('Basic Plan') !== -1;
                    if (hasBasic) {
                        return t.indexOf('Basic Plan') !== -1 && t.indexOf('Upgrade') !== -1;
                    }
                    return t.indexOf('Upgrade to Premium') !== -1;
                });
                var pRect = leafPromo.getBoundingClientRect();
                var pDocTop = pRect.top + scrollY;
                if (pRect.height > 0 && pRect.height <= 90 && pDocTop >= -10 && pDocTop <= 280 && isSafeToHideChrome(leafPromo)) {
                    toHide.push(leafPromo);
                }
            }
        }

        // 5. Hide decorative rainbow bottom strip (strictly near document bottom!),
        //    "Review us on the app store", and "#PrintedByAstro" footer
        var docHeight = Math.max(
            document.body.scrollHeight || 0,
            document.documentElement.scrollHeight || 0
        );
        var footerCandidates = document.querySelectorAll('footer, div');
        for (var f = 0; f < footerCandidates.length; f++) {
            var fel = footerCandidates[f];
            if (fel.classList.contains('ap-hide-chrome')) continue;
            if (fel.closest && fel.closest('.progress, [role="progressbar"], [role="slider"], form, .card, .panel, .modal')) {
                continue;
            }
            var fTxt = (fel.textContent || '').replace(/\s+/g, ' ').trim();
            if (fTxt.length === 0) {
                var fRect = fel.getBoundingClientRect();
                var fDocBottom = fRect.bottom + scrollY;
                var nearDocBottom = fDocBottom >= docHeight - 64;
                if (fRect.width >= vw * 0.85 && fRect.height >= 2 && fRect.height <= 16 && nearDocBottom) {
                    var fStyle = window.getComputedStyle(fel);
                    var bgImg = fStyle.backgroundImage || '';
                    var hasRainbow = bgImg.indexOf('gradient') !== -1 || fel.children.length >= 3;
                    if (hasRainbow && isSafeToHideChrome(fel)) {
                        toHide.push(fel);
                    }
                }
            } else if (fTxt.length < 200 &&
                (fTxt.indexOf('Review us on the app store') !== -1 || fTxt.indexOf('Share a picture of your print') !== -1)) {
                var fRect2 = fel.getBoundingClientRect();
                if (fRect2.width < vw * 0.85 || fRect2.height <= 20 || fRect2.height > 180) continue;
                // Keep the compact footer wrapper (including store badge / social icon siblings) intact
                var leafFooter = findInnermostMatch(fel, function(node) {
                    var t = (node.textContent || '').replace(/\s+/g, ' ').trim();
                    if (t.length === 0 || t.length >= 200) return false;
                    var hasTargetPhrase = t.indexOf('Review us on the app store') !== -1 ||
                        t.indexOf('Share a picture of your print') !== -1;
                    if (!hasTargetPhrase) return false;
                    // Do not descend past sibling links/badges inside the footer
                    var parentLinks = fel.querySelectorAll('a').length;
                    var childLinks = node.querySelectorAll('a').length;
                    return childLinks >= parentLinks;
                });
                if (isSafeToHideChrome(leafFooter)) {
                    toHide.push(leafFooter);
                }
            }
        }

        // Write pass for chrome hiding
        for (var h = 0; h < toHide.length; h++) {
            toHide[h].classList.add('ap-hide-chrome');
        }

        // 6. On Design Library (/files), detect bottom-right floating '+' upload button strictly by geometry
        //    Only hide the web '+' button when AstroMobileChannel is available to show the native FAB.
        var canUseNativeFab = !!(window.AstroMobileChannel && typeof window.AstroMobileChannel.postMessage === 'function');
        if (canUseNativeFab && (path === '/files' || path.indexOf('/files/') === 0)) {
            matchedUploadTrigger = findWebUploadFab(vw, vh);
            if (matchedUploadTrigger) {
                matchedUploadTrigger.classList.add('ap-web-upload-hidden');
            }
        } else {
            if (matchedUploadTrigger) {
                matchedUploadTrigger.classList.remove('ap-web-upload-hidden');
            }
            matchedUploadTrigger = null;
        }
    }

    function hasFixedOrStickyPosition(el) {
        var cur = el;
        for (var depth = 0; depth < 3 && cur && cur !== document.body; depth++) {
            var pos = window.getComputedStyle(cur).position;
            if (pos === 'fixed' || pos === 'sticky') return true;
            cur = cur.parentElement;
        }
        return false;
    }

    function findWebUploadFab(vw, vh) {
        if (matchedUploadTrigger && document.body.contains(matchedUploadTrigger)) {
            return matchedUploadTrigger;
        }
        // Prefer semantic interactive buttons/links first so we never hide an outer wrapper holding popovers
        var primaryBtns = document.querySelectorAll('button, a, [role="button"]');
        for (var i = 0; i < primaryBtns.length; i++) {
            var el = primaryBtns[i];
            if (el.classList.contains('ap-hide-chrome')) continue;
            var rect = el.getBoundingClientRect();
            if (rect.width < 40 || rect.width > 82 || rect.height < 40 || rect.height > 82) continue;
            if (rect.right < vw - 110 || rect.bottom < vh - 160) continue;
            if (!hasFixedOrStickyPosition(el)) continue;
            var txt = (el.textContent || '').trim();
            var hasPlus = txt === '+' || !!el.querySelector('svg, i, [class*="plus"], [class*="add"]');
            if (hasPlus) {
                return el;
            }
        }
        return null;
    }

    function isInsideNav(el) {
        return !!(el && el.closest && el.closest('nav, header, .navbar, .top-bar, .ap-hide-chrome'));
    }

    function measureVisibleRect(el) {
        if (!el || el.nodeType !== 1) return null;
        var cs = window.getComputedStyle(el);
        if (cs.display === 'none' || cs.visibility === 'hidden' || parseFloat(cs.opacity) === 0) {
            return null;
        }
        var rect = el.getBoundingClientRect();
        if (rect.width <= 10 || rect.height <= 10) return null;
        return { rect: rect, style: cs };
    }

    function reportModalState() {
        if (!document.body) return;
        var open = document.body.classList.contains('modal-open') ||
            document.body.classList.contains('ap-toolbar-open');
        if (!open) {
            var modals = document.querySelectorAll(
                '.modal.show, .modal.in, .reveal-modal.open, .popup.open, [role="dialog"]:not([hidden])'
            );
            for (var i = 0; i < modals.length; i++) {
                var cs = window.getComputedStyle(modals[i]);
                if (cs.display !== 'none' && cs.visibility !== 'hidden') {
                    open = true;
                    break;
                }
            }
        }
        if (open !== lastModalOpenState) {
            lastModalOpenState = open;
            postNativeMessage({ type: 'modalState', open: open });
        }
    }

    function reportRouteState() {
        var path = normalizedPathname();
        var auth = isAuthPage();
        var hasUpload = !!(matchedUploadTrigger && document.body && document.body.contains(matchedUploadTrigger));
        var sig = [path, auth ? '1' : '0', discoveredStorageText, discoveredCapturesUrl, hasUpload ? '1' : '0'].join('|');
        if (sig === lastRouteSignature) return;
        lastRouteSignature = sig;
        postNativeMessage({
            type: 'routeState',
            path: path,
            isAuth: auth,
            storageText: discoveredStorageText,
            capturesUrl: discoveredCapturesUrl,
            hasUploadTrigger: hasUpload
        });
    }

    function fixSortDropdownStacking() {
        var triggers = document.querySelectorAll(
            '.btn-group .dropdown-toggle, .dropdown .dropdown-toggle, [data-toggle="dropdown"], [data-bs-toggle="dropdown"], .btn-group button, .toolbar button, .filter-bar button'
        );
        if (triggers.length === 0) return;

        var toolbarRoots = [];
        for (var i = 0; i < triggers.length; i++) {
            var btn = triggers[i];
            if (isInsideNav(btn)) continue;

            var txt = (btn.textContent || '').trim();
            var isSortLabel = txt === 'Created' || txt === 'Name' || txt === 'Size' || txt === 'Modified';
            var isToolbarDropdown = btn.matches && btn.matches(
                '.btn-group .dropdown-toggle, [data-toggle="dropdown"], [data-bs-toggle="dropdown"]'
            ) && btn.closest('.toolbar, .filter-bar, .sort-bar, .library-header, .design-library-header, .btn-group');

            if (!isSortLabel && !isToolbarDropdown) continue;

            var parent = btn.parentElement;
            for (var up = 0; up < 5 && parent && parent !== document.body && parent.id !== 'page-content'; up++) {
                var pRect = parent.getBoundingClientRect();
                if (pRect.height > 0 && pRect.height < 220) {
                    if (toolbarRoots.indexOf(parent) === -1) {
                        toolbarRoots.push(parent);
                    }
                }
                parent = parent.parentElement;
            }
        }

        if (toolbarRoots.length === 0) return;

        for (var t = 0; t < toolbarRoots.length; t++) {
            var root = toolbarRoots[t];
            root.classList.add('ap-toolbar-fix');
            var sib = root.nextElementSibling;
            while (sib) {
                if (toolbarRoots.indexOf(sib) === -1 &&
                    !sib.classList.contains('dropdown-menu') &&
                    !sib.querySelector('.ap-toolbar-fix')) {
                    sib.classList.add('ap-filelist-fix');
                }
                sib = sib.nextElementSibling;
            }
        }
    }

    function isTealColorString(bg) {
        if (!bg) return false;
        var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
        if (!m) return false;
        var r = parseInt(m[1], 10);
        var g = parseInt(m[2], 10);
        var b = parseInt(m[3], 10);
        return (r >= 0 && r <= 130 && g >= 145 && g <= 230 && b >= 140 && b <= 225 && g > r + 35);
    }

    function isPrintButtonCandidate(el, measured) {
        if (!measured || isInsideNav(el)) return false;
        var rect = measured.rect;
        if (rect.width < 28 || rect.width > 88 || rect.height < 28 || rect.height > 88) {
            return false;
        }
        if (rect.left < 120) return false;

        var cls = (typeof el.className === 'string' ? el.className : '').toLowerCase();
        var meta = (
            (el.getAttribute('title') || '') + ' ' +
            (el.getAttribute('aria-label') || '') + ' ' +
            (el.getAttribute('href') || '')
        ).toLowerCase();
        if (cls.indexOf('print') !== -1 || meta.indexOf('print') !== -1) {
            return true;
        }

        if (isTealColorString(measured.style.backgroundColor)) {
            return true;
        }
        // Also check immediate child element in case background is on an inner wrapper
        var firstChild = el.firstElementChild;
        if (firstChild && isTealColorString(window.getComputedStyle(firstChild).backgroundColor)) {
            return true;
        }
        return false;
    }

    function resetFilenameTruncations() {
        var truncated = document.querySelectorAll('.ap-filename-truncate');
        for (var i = 0; i < truncated.length; i++) {
            truncated[i].style.removeProperty('max-width');
            truncated[i].classList.remove('ap-filename-truncate');
        }
    }

    function enhanceDesignLibraryCards() {
        var path = normalizedPathname();
        if (path !== '/files' && path.indexOf('/files/') !== 0) return;

        var vw = window.innerWidth || document.documentElement.clientWidth || 360;
        var candidates = document.querySelectorAll('a, button, .btn, [role="button"]');
        var printBtns = [];

        // Read pass 1: find all visible print buttons
        for (var i = 0; i < candidates.length; i++) {
            var el = candidates[i];
            var measured = measureVisibleRect(el);
            if (isPrintButtonCandidate(el, measured)) {
                printBtns.push({ el: el, rect: measured.rect });
            }
        }
        if (printBtns.length === 0) return;

        // Build O(N) ancestor-to-count map so row detection is O(N), never O(N^2)
        var ancestorCounts = typeof Map !== 'undefined' ? new Map() : null;
        if (ancestorCounts) {
            for (var p = 0; p < printBtns.length; p++) {
                var anc = printBtns[p].el.parentElement;
                for (var d = 0; d < 6 && anc && anc !== document.body; d++) {
                    ancestorCounts.set(anc, (ancestorCounts.get(anc) || 0) + 1);
                    anc = anc.parentElement;
                }
            }
        }

        // Read pass 2: identify single file rows, monochrome file icons, and overlapping filenames
        var cardTags = [];
        var iconBadges = [];
        var truncateUpdates = [];

        for (var b = 0; b < printBtns.length; b++) {
            var btn = printBtns[b].el;
            var btnRect = printBtns[b].rect;

            var row = btn.parentElement;
            var fileRow = null;
            for (var step = 0; step < 6 && row && row !== document.body; step++) {
                if (ancestorCounts && (ancestorCounts.get(row) || 0) > 1) break;
                var rRect = row.getBoundingClientRect();
                if (rRect.width >= vw * 0.65 && rRect.height >= 44 && rRect.height <= 280) {
                    fileRow = row;
                }
                row = row.parentElement;
            }
            if (!fileRow) continue;

            if (fileRow.getAttribute('data-ap-card-styled') !== '1') {
                cardTags.push({ row: fileRow, btn: btn });

                // Find monochrome GCODE/document icon on the left side of the row
                var imgs = fileRow.querySelectorAll('img, svg');
                for (var im = 0; im < imgs.length; im++) {
                    var icon = imgs[im];
                    var iRect = icon.getBoundingClientRect();
                    var src = (icon.getAttribute('src') || '').toLowerCase();
                    var looksLikeDocIcon = icon.tagName === 'SVG' || src.indexOf('gcode') !== -1 || src.indexOf('icon') !== -1 || src.indexOf('stl') !== -1;
                    if (looksLikeDocIcon && iRect.left < 90 && iRect.width >= 24 && iRect.width <= 72) {
                        iconBadges.push(icon);
                        break;
                    }
                }
            }

            // Compute leftmost edge across ALL right-side action buttons in this row (print + '...')
            var minActionLeft = btnRect.left;
            var rowActions = fileRow.querySelectorAll('a, button, .btn, [role="button"]');
            for (var ra = 0; ra < rowActions.length; ra++) {
                var act = rowActions[ra];
                if (act === btn) continue;
                var aMeasured = measureVisibleRect(act);
                if (!aMeasured) continue;
                var aRect = aMeasured.rect;
                var nearTop = aRect.top < btnRect.bottom + 12 && aRect.bottom > btnRect.top - 12;
                if (nearTop && aRect.left > vw * 0.50 && aRect.width <= 84) {
                    if (aRect.left < minActionLeft) {
                        minActionLeft = aRect.left;
                    }
                }
            }

            // Truncate filename cleanly before minActionLeft
            var textEls = fileRow.querySelectorAll('a, [class*="name"], [class*="title"], h4, h5');
            for (var t = 0; t < textEls.length; t++) {
                var textEl = textEls[t];
                if (textEl === btn || textEl.contains(btn) || btn.contains(textEl)) continue;
                var txt = (textEl.textContent || '').trim();
                if (txt.length < 4 || /^\d+(\.\d+)?\s*(kb|mb|gb)$/i.test(txt) || txt === 'normal') continue;

                var tMeasured = measureVisibleRect(textEl);
                if (!tMeasured) continue;
                var elRect = tMeasured.rect;
                if (elRect.left < minActionLeft - 24 && elRect.top < btnRect.bottom + 8) {
                    var allowedWidth = Math.max(90, Math.floor(minActionLeft - elRect.left - 12));
                    truncateUpdates.push({ el: textEl, maxWidth: allowedWidth });
                    break;
                }
            }
        }

        // Write pass
        for (var ct = 0; ct < cardTags.length; ct++) {
            cardTags[ct].row.classList.add('ap-lib-card');
            cardTags[ct].row.setAttribute('data-ap-card-styled', '1');
            cardTags[ct].btn.classList.add('ap-print-btn');
        }
        for (var ib = 0; ib < iconBadges.length; ib++) {
            iconBadges[ib].classList.add('ap-file-type-badge');
        }
        for (var u = 0; u < truncateUpdates.length; u++) {
            truncateUpdates[u].el.classList.add('ap-filename-truncate', 'ap-lib-title');
            truncateUpdates[u].el.style.setProperty('max-width', truncateUpdates[u].maxWidth + 'px', 'important');
        }
    }

    function enhanceMonitorScreen() {
        var path = normalizedPathname();
        if (path !== '/connected' && path.indexOf('/connected/') !== 0) return;

        var vw = window.innerWidth || document.documentElement.clientWidth || 360;
        var hash = (window.location.hash || '').toLowerCase();
        var isControlView = hash.indexOf('#control') === 0;
        var cardsToTag = [];
        var iconsToFix = [];
        var barsToHide = [];

        // On /connected#control/<id> (Camera + Connect/Disconnect + Extruder/Bed gauges),
        // clear any stale overview overlays and tag top-level cards for phone stacking in both Dark & Light modes.
        if (isControlView) {
            closeAllMonitorOverlays(null);
            tagControlViewCards(vw);
            return;
        }

        // Locate colored/status printer cards AND refresh status classes on already-tagged cards
        var blocks = document.querySelectorAll('div, section, article');
        for (var i = 0; i < blocks.length; i++) {
            var el = blocks[i];
            if (el.classList.contains('ap-hide-chrome')) continue;

            // Keep live printer status styling in sync when WebSocket updates status text
            if (el.classList.contains('ap-monitor-card')) {
                var liveTxt = el.textContent || '';
                var liveError = liveTxt.indexOf('Not Operational') !== -1 ||
                    liveTxt.indexOf('Offline') !== -1 ||
                    liveTxt.indexOf('Disconnected') !== -1;
                cardsToTag.push({ el: el, isError: liveError, alreadyTagged: true });
                continue;
            }
            if (el.closest && el.closest('.ap-monitor-card')) continue;

            var rect = el.getBoundingClientRect();

            // Detect narrow vertical accent bar element adjacent to a printer card
            if (rect.width >= 1 && rect.width <= 8 && rect.height >= 24 && rect.height <= 260 && (el.textContent || '').trim() === '') {
                var bBg = window.getComputedStyle(el).backgroundColor || '';
                var bm = bBg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
                if (bm && parseInt(bm[1], 10) > 180 && parseInt(bm[2], 10) < 130 && parseInt(bm[3], 10) < 130) {
                    barsToHide.push(el);
                }
                continue;
            }

            if (rect.width < 150 || rect.width > vw || rect.height < 120 || rect.height > 620) continue;
            var txt = el.textContent || '';
            var isPrinterStatusCard = txt.indexOf('Not Operational') !== -1 ||
                txt.indexOf('Operational') !== -1 ||
                txt.indexOf('Printing') !== -1 ||
                txt.indexOf('Paused') !== -1 ||
                txt.indexOf('Not Ready') !== -1 ||
                txt.indexOf('Offline') !== -1;
            if (!isPrinterStatusCard) continue;

            var cs = window.getComputedStyle(el);
            var bg = cs.backgroundColor || '';
            var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
            if (m) {
                var r = parseInt(m[1], 10);
                var g = parseInt(m[2], 10);
                var bVal = parseInt(m[3], 10);
                var alpha = m[4] !== undefined ? parseFloat(m[4]) : 1;
                if (alpha < 0.7) continue;
                var isReddish = r > 180 && g < 130 && bVal < 130;
                var isGreenish = g > 140 && g > r + 25;
                var isAmber = r > 180 && g >= 110 && g <= 215 && bVal < 110;
                var isStatusBox = (Math.abs(r - g) <= 15 && Math.abs(g - bVal) <= 15 && r >= 120 && r <= 235 &&
                    rect.width <= vw - 24 && rect.height <= 460 &&
                    (txt.indexOf('Camera/Controls') !== -1 || parseFloat(cs.borderRadius) >= 4));
                if (isReddish || isGreenish || isAmber || isStatusBox) {
                    cardsToTag.push({
                        el: el,
                        isError: isReddish || txt.indexOf('Not Operational') !== -1 || txt.indexOf('Offline') !== -1,
                        alreadyTagged: false
                    });
                }
            }
        }

        // Deduplicate nested card matches: keep only the outermost container so one printer = one .ap-monitor-card
        var dedupedCards = [];
        for (var dc = 0; dc < cardsToTag.length; dc++) {
            var cand = cardsToTag[dc];
            var isNestedInsideAnother = false;
            for (var dc2 = 0; dc2 < cardsToTag.length; dc2++) {
                if (dc === dc2) continue;
                if (cardsToTag[dc2].el.contains(cand.el)) {
                    isNestedInsideAnother = true;
                    break;
                }
            }
            if (!isNestedInsideAnother) {
                dedupedCards.push(cand);
            } else if (cand.alreadyTagged) {
                cand.el.classList.remove('ap-monitor-card', 'ap-monitor-card-error', 'ap-monitor-card-ok');
            }
        }
        cardsToTag = dedupedCards;

        // Normalize icon aspect ratios near Online/Offline status headers
        var mediaEls = document.querySelectorAll('img, svg');
        for (var j = 0; j < mediaEls.length; j++) {
            var media = mediaEls[j];
            if (isInsideNav(media)) continue;
            var mRect = media.getBoundingClientRect();
            if (mRect.width > 0 && mRect.height > 0 && mRect.width <= 48 && mRect.height <= 64) {
                var ratio = mRect.height / mRect.width;
                if (ratio > 1.4 || ratio < 0.65) {
                    iconsToFix.push(media);
                }
            }
        }

        for (var c = 0; c < cardsToTag.length; c++) {
            var item = cardsToTag[c];
            item.el.classList.add('ap-monitor-card');
            item.el.classList.toggle('ap-monitor-card-error', item.isError);
            item.el.classList.toggle('ap-monitor-card-ok', !item.isError);
            if (!item.alreadyTagged && item.el.parentElement && item.el.parentElement !== document.body) {
                item.el.parentElement.classList.add('ap-monitor-wrap');
            }
        }
        for (var k = 0; k < iconsToFix.length; k++) {
            iconsToFix[k].classList.add('ap-monitor-icon-fix');
        }
        for (var bh = 0; bh < barsToHide.length; bh++) {
            barsToHide[bh].classList.add('ap-monitor-bar-fix');
        }

        // Disable "Set Filament info" tooltips/triggers and make the entire astrobox device unit
        // open the Camera/Controls + Launch astrobox overlay on tap.
        var tooltips = document.querySelectorAll('.tooltip, [role="tooltip"]');
        for (var tt = 0; tt < tooltips.length; tt++) {
            var ttTxt = (tooltips[tt].textContent || '').toLowerCase();
            if (ttTxt.indexOf('set filament info') !== -1 || ttTxt.indexOf('filament info') !== -1) {
                tooltips[tt].classList.add('ap-hide-chrome');
            }
        }

        // Remove stale .ap-monitor-device-unit tags if DOM structure changed (e.g. multiple printers loaded)
        var existingUnits = document.querySelectorAll('.ap-monitor-device-unit');
        for (var eu = 0; eu < existingUnits.length; eu++) {
            if (existingUnits[eu].querySelectorAll('.ap-monitor-card').length !== 1) {
                existingUnits[eu].classList.remove('ap-monitor-device-unit', 'ap-actions-visible');
            }
        }

        var cards = document.querySelectorAll('.ap-monitor-card');
        for (var ci = 0; ci < cards.length; ci++) {
            var cardEl = cards[ci];
            var cardRect = cardEl.getBoundingClientRect();

            // Walk up to find the INNERMOST (tightest) single device unit containing both header (astrobox/Online/spool) & this card
            var unit = cardEl.parentElement;
            var bestUnit = cardEl;
            for (var step = 0; step < 6 && unit && unit !== document.body && unit.id !== 'page-content'; step++) {
                if (unit.querySelectorAll('.ap-monitor-card').length > 1) break;
                if (unit.id === 'main' || unit.tagName === 'MAIN' || unit.classList.contains('ap-toolbar-fix')) break;
                if (unit.querySelector('form')) break;
                var uRect = unit.getBoundingClientRect();
                if (cardRect.height > 0 && uRect.height > cardRect.height + 180) break;
                var uTxt = unit.textContent || '';
                if (uTxt.indexOf('Online') !== -1 || uTxt.indexOf('Offline') !== -1) {
                    bestUnit = unit;
                    break; // Stop at the tightest wrapper enclosing header + card
                }
                unit = unit.parentElement;
            }
            bestUnit.classList.add('ap-monitor-device-unit');

            // Locate the overlay containing "Camera/Controls" and "Launch" inside this device unit
            var overlayEl = bestUnit.querySelector('.ap-monitor-actions-overlay');
            if (!overlayEl) {
                var overlayCandidates = bestUnit.querySelectorAll('div, section, ul');
                var bestOverlay = null;
                for (var ov = 0; ov < overlayCandidates.length; ov++) {
                    var oEl = overlayCandidates[ov];
                    if (oEl === bestUnit || oEl === cardEl) continue;
                    var oTxt = oEl.textContent || '';
                    if (oTxt.indexOf('Camera/Controls') !== -1 && oTxt.indexOf('Launch') !== -1) {
                        if (!bestOverlay || bestOverlay.contains(oEl)) {
                            bestOverlay = oEl;
                        }
                    }
                }
                if (bestOverlay) {
                    // Scan ALL ancestors strictly inside bestUnit (not stopping at non-hidden intermediate wrappers,
                    // because opacity/display do not inherit) and promote to the outermost hidden overlay container.
                    var outerHidden = null;
                    var ovParent = bestOverlay.parentElement;
                    while (ovParent && ovParent !== bestUnit && ovParent !== cardEl && !ovParent.contains(cardEl)) {
                        var ovSt = window.getComputedStyle(ovParent);
                        if (ovSt && (ovSt.display === 'none' || ovSt.visibility === 'hidden' || parseFloat(ovSt.opacity) < 0.5)) {
                            outerHidden = ovParent;
                        }
                        ovParent = ovParent.parentElement;
                    }
                    if (outerHidden) {
                        bestOverlay = outerHidden;
                    }
                    bestOverlay.classList.add('ap-monitor-actions-overlay');
                    overlayEl = bestOverlay;
                }
            }

            // Disable ONLY filament/spool tooltip triggers inside this device unit (never touching overlay or unrelated buttons)
            var tipTriggers = bestUnit.querySelectorAll(
                '[data-tooltip], [data-selector], .has-tip, [title], [data-original-title], [aria-describedby], [class*="filament" i], [class*="spool" i]'
            );
            for (var tf = 0; tf < tipTriggers.length; tf++) {
                var trig = tipTriggers[tf];
                if (trig === bestUnit || trig === cardEl || trig.contains(cardEl)) continue;
                if (overlayEl && (overlayEl === trig || overlayEl.contains(trig))) continue;
                var trigText = (trig.textContent || '');
                if (trigText.indexOf('Camera/Controls') !== -1 || trigText.indexOf('Launch') !== -1) continue;

                var attrStr = (
                    (trig.getAttribute('title') || '') + ' ' +
                    (trig.getAttribute('data-original-title') || '') + ' ' +
                    (trig.getAttribute('aria-label') || '') + ' ' +
                    (typeof trig.className === 'string' ? trig.className : '')
                ).toLowerCase();
                var isFilamentTrigger = attrStr.indexOf('filament') !== -1 || attrStr.indexOf('spool') !== -1;

                if (!isFilamentTrigger) {
                    var refId = trig.getAttribute('aria-describedby') || trig.getAttribute('data-selector') || '';
                    if (refId) {
                        var refTip = document.getElementById(refId) ||
                            document.querySelector('.tooltip[data-selector="' + refId.replace(/"/g, '') + '"]');
                        if (refTip && (refTip.textContent || '').toLowerCase().indexOf('filament') !== -1) {
                            isFilamentTrigger = true;
                        }
                    }
                }
                if (!isFilamentTrigger && (trig.hasAttribute('data-tooltip') || trig.classList.contains('has-tip')) && !cardEl.contains(trig)) {
                    var trigRect = trig.getBoundingClientRect();
                    if (cardRect.top > 0 && trigRect.bottom <= cardRect.top + 16) {
                        isFilamentTrigger = true;
                    }
                }
                if (!isFilamentTrigger) continue;

                trig.removeAttribute('data-tooltip');
                trig.removeAttribute('data-selector');
                trig.removeAttribute('title');
                trig.removeAttribute('data-original-title');
                trig.removeAttribute('aria-describedby');
                trig.classList.remove('has-tip');
                trig.classList.add('ap-filament-disabled');
            }
        }
    }

    function closeAllMonitorOverlays(exceptUnit) {
        var openUnits = document.querySelectorAll('.ap-monitor-device-unit.ap-actions-visible');
        for (var i = 0; i < openUnits.length; i++) {
            if (exceptUnit && openUnits[i] === exceptUnit) continue;
            openUnits[i].classList.remove('ap-actions-visible');
            var ovl = openUnits[i].querySelector('.ap-monitor-actions-overlay');
            if (ovl) {
                ovl.classList.remove('ap-overlay-force-show');
            }
        }
    }

    function findOverlayActionTarget(target, overlay) {
        if (!target || !overlay || !overlay.contains(target)) return null;
        var interactive = target.closest ? target.closest('a, button, .btn, [role="button"]') : null;
        if (interactive && overlay.contains(interactive) && interactive !== overlay) {
            var iTxt = (interactive.textContent || '').trim();
            // Reject explicit close buttons ("×" / "Close") so tapping them closes the overlay cleanly
            if (iTxt !== '×' && iTxt.toLowerCase() !== 'close') {
                return interactive;
            }
            return null;
        }
        // Fallback for non-<a>/non-<button> clickable action rows inside the overlay
        var cur = target;
        while (cur && cur !== overlay) {
            var t = (cur.textContent || '').replace(/\s+/g, ' ').trim();
            var hasCam = t.indexOf('Camera/Controls') !== -1;
            var hasLaunch = t.indexOf('Launch') !== -1;
            // Match a single action item (not the backdrop holding both actions)
            if ((hasCam !== hasLaunch) && t.length <= 36) {
                return cur;
            }
            cur = cur.parentElement;
        }
        return null;
    }

    function tagControlViewCards(vw) {
        var containers = document.querySelectorAll('div, section, article');
        var candidates = [];
        for (var i = 0; i < containers.length; i++) {
            var el = containers[i];
            if (el.classList.contains('ap-hide-chrome') || el.classList.contains('ap-control-card')) continue;
            if (el.closest && el.closest('.ap-control-card')) continue;
            var cs = window.getComputedStyle(el);
            var bg = cs.backgroundColor || '';
            var isSurfaceCard = el.classList.contains('ap-dark-surface');
            if (!isSurfaceCard) {
                var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
                if (!m) continue;
                var r = parseInt(m[1], 10);
                var g = parseInt(m[2], 10);
                var b = parseInt(m[3], 10);
                var alpha = m[4] !== undefined ? parseFloat(m[4]) : 1;
                if (alpha < 0.85) continue;
                if (!(Math.abs(r - g) <= 12 && Math.abs(g - b) <= 12 && r >= 240)) continue;
            }
            var rect = el.getBoundingClientRect();
            if (rect.width < 120 || rect.height < 48 || rect.width > vw + 4) continue;
            if (isCircularElement(cs, rect)) continue;
            candidates.push(el);
        }
        // Keep only outermost cards so nested panels inside a card are not stretched
        for (var j = 0; j < candidates.length; j++) {
            var node = candidates[j];
            var nested = false;
            for (var k = 0; k < candidates.length; k++) {
                if (j !== k && candidates[k].contains(node)) {
                    nested = true;
                    break;
                }
            }
            if (!nested) {
                node.classList.add('ap-control-card');
            }
        }
    }

    function clampOpenPopupsNow() {
        clampRafId = null;
        if (!document.body) return;

        var vw = window.innerWidth || document.documentElement.clientWidth || 360;
        var menuNodes = document.querySelectorAll(
            '.dropdown-menu, [role="menu"], [role="listbox"], .popover, .context-menu, .action-menu, .options-menu, [class*="dropdown-menu"], [class*="popup-menu"], .dropdown > ul, .btn-group > ul'
        );

        for (var r = 0; r < menuNodes.length; r++) {
            if (menuNodes[r].getAttribute('data-ap-clamped') === '1') {
                menuNodes[r].style.removeProperty('margin-left');
                menuNodes[r].removeAttribute('data-ap-clamped');
            }
        }
        var boosted = document.querySelectorAll('.ap-menu-open-row');
        for (var b = 0; b < boosted.length; b++) {
            boosted[b].classList.remove('ap-menu-open-row');
        }

        var openMenus = [];
        var hasOpenToolbarMenu = false;
        for (var i = 0; i < menuNodes.length; i++) {
            var menu = menuNodes[i];
            if (isInsideNav(menu)) continue;
            var measured = measureVisibleRect(menu);
            if (!measured) continue;

            if (menu.closest && menu.closest('.ap-toolbar-fix')) {
                hasOpenToolbarMenu = true;
            }

            var rect = measured.rect;
            var marginShift = 0;
            if (rect.right > vw - 8) {
                var overflowRight = Math.ceil(rect.right - (vw - 8));
                var shiftLeft = Math.min(overflowRight, Math.max(0, Math.floor(rect.left - 8)));
                if (shiftLeft > 0) marginShift = -shiftLeft;
            } else if (rect.left < 8) {
                var shiftRight = Math.ceil(8 - rect.left);
                if (shiftRight > 0) marginShift = shiftRight;
            }

            openMenus.push({ menu: menu, marginShift: marginShift });
        }

        document.body.classList.toggle('ap-toolbar-open', hasOpenToolbarMenu);

        for (var k = 0; k < openMenus.length; k++) {
            var item = openMenus[k];
            item.menu.classList.add('ap-dropdown-menu');

            var insideModal = item.menu.closest && item.menu.closest('.modal, .reveal-modal, [role="dialog"]');
            if (!insideModal) {
                var anc = item.menu.parentElement;
                for (var up = 0; up < 5 && anc && anc !== document.body && anc.id !== 'page-content'; up++) {
                    if (anc.classList.contains('ap-filelist-fix') ||
                        anc.classList.contains('modal') ||
                        anc.classList.contains('modal-dialog') ||
                        anc.classList.contains('modal-content') ||
                        anc.classList.contains('reveal-modal') ||
                        anc.getAttribute('role') === 'dialog') {
                        break;
                    }
                    if (window.getComputedStyle(anc).position === 'fixed') break;
                    anc.classList.add('ap-menu-open-row');
                    anc = anc.parentElement;
                }
            }

            if (item.marginShift !== 0) {
                item.menu.style.setProperty('margin-left', item.marginShift + 'px', 'important');
                item.menu.setAttribute('data-ap-clamped', '1');
            }
        }
    }

    function scheduleClampPopups() {
        if (clampRafId !== null) return;
        clampRafId = window.requestAnimationFrame(clampOpenPopupsNow);
    }

    function emitTouchSuppress(suppress) {
        if (suppress === lastTouchSuppress) return;
        lastTouchSuppress = suppress;
        postNativeMessage({ type: 'touchSuppress', suppress: suppress });
    }

    function isInteractiveScrollOrCanvas(target) {
        var el = target;
        while (el && el !== document.body && el !== document.documentElement) {
            var tag = el.tagName;
            if (tag === 'CANVAS') return true;
            if (tag === 'INPUT' && (el.type || '').toLowerCase() === 'range') return true;
            if (el.nodeType === 1) {
                if (el.getAttribute('role') === 'slider') return true;
                var hasVScroll = el.scrollTop > 0;
                var hasHScroll = el.scrollWidth > el.clientWidth + 2;
                if (hasVScroll || hasHScroll) {
                    var cs = window.getComputedStyle(el);
                    if (hasVScroll && (cs.overflowY === 'auto' || cs.overflowY === 'scroll')) return true;
                    if (hasHScroll && (cs.overflowX === 'auto' || cs.overflowX === 'scroll')) return true;
                    if (cs.touchAction === 'none' || cs.touchAction === 'pan-x') return true;
                }
            }
            el = el.parentElement;
        }
        return false;
    }

    function hasElementNode(nodeList) {
        if (!nodeList || nodeList.length === 0) return false;
        for (var i = 0; i < nodeList.length; i++) {
            if (nodeList[i].nodeType === 1) return true;
        }
        return false;
    }

    function installBodyObservers() {
        if (window.__astroBodyObserverInstalled) return;
        if (!document.body || typeof MutationObserver === 'undefined') return;

        var treeObserver = new MutationObserver(function(mutations) {
            for (var i = 0; i < mutations.length; i++) {
                if (hasElementNode(mutations[i].addedNodes)) {
                    scheduleApply();
                    return;
                }
            }
        });
        treeObserver.observe(document.body, {
            childList: true,
            subtree: true
        });

        var bodyClassObserver = new MutationObserver(function() {
            reportModalState();
        });
        bodyClassObserver.observe(document.body, {
            attributes: true,
            attributeFilter: ['class']
        });

        window.__astroBodyObserverInstalled = true;
    }

    function scheduleApply() {
        if (applyTimer !== null) return;
        applyTimer = setTimeout(function() {
            applyTimer = null;
            applyAll();
        }, 220);
    }

    function isCircularElement(cs, rect) {
        var br = (cs.borderRadius || '').trim();
        if (!br || br === '0px') return false;
        if (br.indexOf('50%') !== -1) return true;
        var px = parseFloat(br);
        if (!isNaN(px) && px >= Math.min(rect.width, rect.height) * 0.4) {
            return true;
        }
        return false;
    }

    function enhanceLightSurfacesForDarkMode() {
        if (isAuthPage() || currentTheme !== 'dark' || !document.body) return;
        var path = normalizedPathname();
        // Skip AstroCenter launcher tiles so colorful icon squares stay vibrant
        if (path === '/' || path === '') return;

        var vw = window.innerWidth || document.documentElement.clientWidth || 360;
        var containers = document.querySelectorAll('div, section, article, ul, form, fieldset');
        var surface1Nodes = [];
        var surface2Nodes = [];

        for (var i = 0; i < containers.length; i++) {
            var el = containers[i];
            if (checkedSurfaceNodes && checkedSurfaceNodes.has(el)) continue;
            if (el.classList.contains('ap-hide-chrome') ||
                el.classList.contains('ap-dark-surface') ||
                el.classList.contains('ap-dark-subsurface') ||
                el.classList.contains('ap-file-type-badge') ||
                el.classList.contains('ap-print-btn')) {
                continue;
            }
            // Check backgroundColor BEFORE getBoundingClientRect to skip transparent nodes cheaply
            var cs = window.getComputedStyle(el);
            var bg = cs.backgroundColor || '';
            if (!bg || bg === 'transparent' || bg === 'rgba(0, 0, 0, 0)') {
                if (checkedSurfaceNodes) checkedSurfaceNodes.add(el);
                continue;
            }

            var m = bg.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)/);
            if (!m) {
                if (checkedSurfaceNodes) checkedSurfaceNodes.add(el);
                continue;
            }
            var r = parseInt(m[1], 10);
            var g = parseInt(m[2], 10);
            var b = parseInt(m[3], 10);
            var alpha = m[4] !== undefined ? parseFloat(m[4]) : 1;
            if (alpha < 0.85) {
                if (checkedSurfaceNodes) checkedSurfaceNodes.add(el);
                continue;
            }

            var isNeutralLight = Math.abs(r - g) <= 12 && Math.abs(g - b) <= 12;
            if (!isNeutralLight || r < 215) {
                if (checkedSurfaceNodes) checkedSurfaceNodes.add(el);
                continue;
            }

            var rect = el.getBoundingClientRect();
            if (rect.width < 120 || rect.height < 48 || rect.width > vw + 4) continue;

            // Never square off circular radial gauge dials
            if (isCircularElement(cs, rect)) {
                if (checkedSurfaceNodes) checkedSurfaceNodes.add(el);
                continue;
            }

            if (r >= 245 && g >= 245 && b >= 245) {
                surface1Nodes.push(el);
            } else if (r >= 215 && g >= 215 && b >= 215 && r < 245) {
                surface2Nodes.push(el);
            }
        }

        for (var s1 = 0; s1 < surface1Nodes.length; s1++) {
            surface1Nodes[s1].classList.add('ap-dark-surface');
        }
        for (var s2 = 0; s2 < surface2Nodes.length; s2++) {
            surface2Nodes[s2].classList.add('ap-dark-subsurface');
        }
    }

    function applyAll(optionalTheme) {
        if (optionalTheme === 'dark' || optionalTheme === 'light') {
            currentTheme = optionalTheme;
        }
        applyCockpitAttributes();
        ensureViewport();
        ensureStyle(true);
        if (!document.body) return;
        hideAnnouncementBanners();
        extractAndHideWebChrome();
        fixSortDropdownStacking();
        enhanceDesignLibraryCards();
        enhanceMonitorScreen();
        enhanceLightSurfacesForDarkMode();
        scheduleClampPopups();
        reportModalState();
        reportRouteState();
        installBodyObservers();
    }

    window.__astroMobileApply = applyAll;
    window.__astroSetTheme = function(theme) {
        if (theme === 'dark' || theme === 'light') {
            currentTheme = theme;
            if (typeof WeakSet === 'function') {
                checkedSurfaceNodes = new WeakSet();
            }
            applyCockpitAttributes();
            if (theme === 'dark') {
                enhanceLightSurfacesForDarkMode();
            }
        }
    };
    window.__astroTriggerUpload = function() {
        if (matchedUploadTrigger && document.body && document.body.contains(matchedUploadTrigger)) {
            var clickTarget = matchedUploadTrigger;
            if (clickTarget.tagName === 'DIV') {
                var innerBtn = clickTarget.querySelector('button, a, [role="button"]');
                if (innerBtn) clickTarget = innerBtn;
            }
            clickTarget.click();
            return true;
        }
        var fileInput = document.querySelector('input[type="file"]');
        if (fileInput) {
            fileInput.click();
            return true;
        }
        return false;
    };

    installEarlyHeadObserver();
    if (document.body) {
        applyAll();
    }

    if (!window.__astroMobileHooksInstalled) {
        window.__astroMobileHooksInstalled = true;

        if (!document.body) {
            document.addEventListener('DOMContentLoaded', function() {
                if (headObserver) {
                    headObserver.disconnect();
                    headObserver = null;
                }
                applyAll();
            }, { once: true });
        }

        var isForwardingMonitorClick = false;

        document.addEventListener('click', function(e) {
            if (isForwardingMonitorClick) return;
            var target = e.target;

            // On Monitor overview (/connected without #control), tapping anywhere on the astrobox unit
            // (including astrobox, Online, spool area, or Ender-3) toggles Camera/Controls & Launch astrobox
            // and never triggers "Set Filament info".
            var curPath = normalizedPathname();
            var curHash = (window.location.hash || '').toLowerCase();
            if ((curPath === '/connected' || curPath.indexOf('/connected/') === 0) && curHash.indexOf('#control') !== 0) {
                var unit = target && target.closest ? target.closest('.ap-monitor-device-unit') : null;
                if (unit) {
                    var overlay = unit.querySelector('.ap-monitor-actions-overlay');
                    var isOpen = unit.classList.contains('ap-actions-visible');

                    // Only let clicks pass through when the overlay is explicitly open AND the tap hits
                    // a real action target (Camera/Controls or Launch astrobox), never on first-tap :hover or backdrop.
                    if (isOpen && overlay && findOverlayActionTarget(target, overlay)) {
                        return;
                    }

                    e.preventDefault();
                    e.stopPropagation();
                    if (typeof e.stopImmediatePropagation === 'function') {
                        e.stopImmediatePropagation();
                    }

                    closeAllMonitorOverlays(unit);

                    var shouldOpen = !isOpen;
                    unit.classList.toggle('ap-actions-visible', shouldOpen);
                    if (overlay) {
                        if (shouldOpen) {
                            if (window.getComputedStyle(overlay).display === 'none') {
                                overlay.classList.add('ap-overlay-force-show');
                            }
                        } else {
                            overlay.classList.remove('ap-overlay-force-show');
                        }
                    } else if (shouldOpen) {
                        // Fallback if overlay isn't in DOM yet until clicked
                        var card = unit.querySelector('.ap-monitor-card');
                        if (card) {
                            isForwardingMonitorClick = true;
                            try {
                                card.click();
                            } finally {
                                isForwardingMonitorClick = false;
                            }
                        }
                    }
                    return;
                } else {
                    // Tapped outside any printer unit: close all open Camera/Controls overlays
                    closeAllMonitorOverlays(null);
                }
            }

            if (target && target.closest && target.closest('button, a, .btn, [role="button"], .dropdown, .btn-group')) {
                scheduleClampPopups();
                setTimeout(function() {
                    scheduleClampPopups();
                    reportModalState();
                }, 120);
            } else if (document.body && document.body.classList.contains('ap-toolbar-open')) {
                scheduleClampPopups();
            }
        }, true);

        document.addEventListener('keydown', function(e) {
            if (e.key === 'Escape') {
                scheduleClampPopups();
                reportModalState();
            }
        }, true);

        // Deduplicated, multi-touch-safe touch suppression for SwipeRefreshLayout
        document.addEventListener('touchstart', function(e) {
            emitTouchSuppress(isInteractiveScrollOrCanvas(e.target));
        }, { passive: true, capture: true });

        document.addEventListener('touchend', function(e) {
            if (!e.touches || e.touches.length === 0) {
                emitTouchSuppress(false);
            }
        }, { passive: true, capture: true });

        document.addEventListener('touchcancel', function() {
            emitTouchSuppress(false);
        }, { passive: true, capture: true });

        // Throttled scroll direction updates on Design Library for auto-hiding native Upload FAB
        window.addEventListener('scroll', function() {
            var path = normalizedPathname();
            if (path !== '/files' && path.indexOf('/files/') !== 0) return;
            var now = Date.now();
            if (now - lastScrollEmitTs < 150) return;
            var curY = window.scrollY || 0;
            var delta = curY - lastScrollY;
            if (Math.abs(delta) < 16) return;
            lastScrollY = curY;
            lastScrollEmitTs = now;
            postNativeMessage({ type: 'scrollDir', down: delta > 0 && curY > 60 });
        }, { passive: true });

        var onRouteChanged = function() {
            lastRouteSignature = '';
            lastStorageScanRoute = '';
            if (typeof WeakSet === 'function') {
                checkedSurfaceNodes = new WeakSet();
            }
            closeAllMonitorOverlays(null);
            scheduleApply();
        };

        var wrapHistory = function(methodName) {
            var original = history[methodName];
            if (typeof original === 'function') {
                history[methodName] = function() {
                    var result = original.apply(this, arguments);
                    onRouteChanged();
                    return result;
                };
            }
        };
        wrapHistory('pushState');
        wrapHistory('replaceState');
        window.addEventListener('popstate', onRouteChanged);
        window.addEventListener('hashchange', onRouteChanged);

        var resizeTimer = null;
        window.addEventListener('resize', function() {
            var currentWidth = window.innerWidth || (document.documentElement && document.documentElement.clientWidth) || 0;
            if (currentWidth !== lastViewportWidth) {
                lastViewportWidth = currentWidth;
                if (resizeTimer !== null) clearTimeout(resizeTimer);
                resizeTimer = setTimeout(function() {
                    resizeTimer = null;
                    resetFilenameTruncations();
                    window.requestAnimationFrame(function() { applyAll(); });
                }, 150);
            }
        });
    }
})();
