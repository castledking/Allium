/**
 * Allium Native Voting Portal - Frontend Client
 */
(function () {
    'use strict';

    // State
    const state = {
        basePath: '',
        publicInfo: null,
        session: null,
        availability: null,
        serverTimeOffset: 0,
        eventSource: null,
        pollTimer: null,
        countdownTimer: null
    };

    // DOM Elements
    const elements = {
        loadingState: document.getElementById('loading-state'),
        errorBanner: document.getElementById('error-banner'),
        errorMessage: document.getElementById('error-message'),
        personalizedDashboard: document.getElementById('personalized-dashboard'),
        publicDashboard: document.getElementById('public-dashboard'),
        serverTitle: document.getElementById('server-title'),
        serverIpBox: document.getElementById('server-ip-box'),
        serverIpText: document.getElementById('server-ip-text'),
        copyBadge: document.getElementById('copy-badge'),
        authActions: document.getElementById('auth-actions'),
        toastContainer: document.getElementById('toast-container'),

        // Player Profile
        playerAvatar: document.getElementById('player-avatar'),
        playerName: document.getElementById('player-name'),
        liveSyncBadge: document.getElementById('live-sync-badge'),
        statTotalVotes: document.getElementById('stat-total-votes'),
        statCurrentStreak: document.getElementById('stat-current-streak'),
        statHighestStreak: document.getElementById('stat-highest-streak'),
        statAvailableSites: document.getElementById('stat-available-sites'),
        sitesGrid: document.getElementById('sites-grid'),
        publicSitesGrid: document.getElementById('public-sites-grid'),
        refreshButton: document.getElementById('refresh-button')
    };

    // The page's base path (web.path), written into a meta tag by the server
    function detectBasePath() {
        const meta = document.querySelector('meta[name="allium-base"]');
        if (meta && meta.content && !meta.content.includes('{{')) return meta.content.replace(/\/$/, '');
        return '';
    }

    // Helper: Fetch JSON with error handling
    async function fetchJson(endpoint, options = {}) {
        const url = state.basePath + endpoint;
        const res = await fetch(url, {
            ...options,
            headers: {
                'Accept': 'application/json',
                ...(options.headers || {})
            }
        });
        if (!res.ok) {
            throw new Error(`HTTP ${res.status}: ${res.statusText}`);
        }
        return await res.json();
    }

    // Toast Notification
    function showToast(message, duration = 4000) {
        if (!elements.toastContainer) return;
        const toast = document.createElement('div');
        toast.className = 'toast';
        toast.innerHTML = `<span>★</span><span>${escapeHtml(message)}</span>`;
        elements.toastContainer.appendChild(toast);
        setTimeout(() => {
            toast.style.opacity = '0';
            toast.style.transform = 'translateY(-10px)';
            toast.style.transition = 'all 0.3s ease';
            setTimeout(() => toast.remove(), 300);
        }, duration);
    }

    function escapeHtml(str) {
        if (!str) return '';
        const div = document.createElement('div');
        div.textContent = str;
        return div.innerHTML;
    }

    // Format millisecond duration into HH:MM:SS
    function formatDuration(ms) {
        if (ms <= 0) return '00:00:00';
        const totalSeconds = Math.floor(ms / 1000);
        const hours = Math.floor(totalSeconds / 3600);
        const minutes = Math.floor((totalSeconds % 3600) / 60);
        const seconds = totalSeconds % 60;

        const pad = (n) => String(n).padStart(2, '0');
        if (hours > 0) {
            return `${hours}h ${pad(minutes)}m ${pad(seconds)}s`;
        }
        return `${pad(minutes)}m ${pad(seconds)}s`;
    }

    // Load Public Info & Theme
    async function loadPublicInfo() {
        try {
            const info = await fetchJson('/api/public/info');
            state.publicInfo = info;

            if (elements.serverTitle && info.serverName) {
                elements.serverTitle.textContent = info.serverName;
            }
            if (elements.serverIpText && info.serverIp) {
                elements.serverIpText.textContent = info.serverIp;
            }
            if (elements.serverIpBox && !info.serverIp) {
                elements.serverIpBox.classList.add('hidden');
            }
            if (info.pageTitle) {
                document.title = info.pageTitle;
            }

            // Apply custom theme colors if present
            if (info.theme) {
                const root = document.documentElement;
                if (info.theme.primaryColor) root.style.setProperty('--primary-color', info.theme.primaryColor);
                if (info.theme.accentColor) root.style.setProperty('--accent-color', info.theme.accentColor);
                if (info.theme.backgroundColor) root.style.setProperty('--bg-color', info.theme.backgroundColor);
                if (info.theme.cardBackground) root.style.setProperty('--card-bg', info.theme.cardBackground);
            }

            return info;
        } catch (err) {
            console.warn('Could not load public server info:', err);
            return null;
        }
    }

    // Check Authentication Session
    async function checkSession() {
        try {
            const session = await fetchJson('/api/session');
            state.session = session;
            return session;
        } catch (err) {
            console.warn('Could not verify session:', err);
            state.session = { authenticated: false };
            return state.session;
        }
    }

    // Load Personalized Availability
    async function loadAvailability(silent = false) {
        try {
            if (!silent) hideError();
            const report = await fetchJson('/api/availability');
            state.availability = report;

            // Calculate clock difference between client and server
            if (report.serverTime) {
                state.serverTimeOffset = report.serverTime - Date.now();
            }

            renderPersonalizedDashboard(report);
        } catch (err) {
            console.error('Failed loading availability:', err);
            if (!silent) {
                showError('Could not retrieve personalized voting availability. Reconnecting...');
            }
        }
    }

    // Render Authenticated Dashboard
    function renderPersonalizedDashboard(report) {
        elements.loadingState.classList.add('hidden');
        elements.publicDashboard.classList.add('hidden');
        elements.personalizedDashboard.classList.remove('hidden');

        // Player Info
        elements.playerName.textContent = report.playerName || 'Player';
        const avatarUrl = state.session.avatarUrl || `https://mc-heads.net/avatar/${report.playerName}/64`;
        elements.playerAvatar.src = avatarUrl;

        // Stats
        elements.statTotalVotes.textContent = (report.totalVotes || 0).toLocaleString();
        elements.statCurrentStreak.innerHTML = `${report.currentStreak || 0} <span class="streak-flame">🔥</span>`;
        elements.statHighestStreak.textContent = `${report.highestStreak || 0} Days`;
        elements.statAvailableSites.textContent = `${report.availableCount || 0} / ${report.totalSites || 0}`;

        // Auth Actions (Logout Button)
        elements.authActions.innerHTML = `
            <button id="logout-button" class="btn btn-secondary btn-sm" title="Log out of this browser">
                Log Out
            </button>
        `;
        document.getElementById('logout-button')?.addEventListener('click', handleLogout);

        // Render Sites Cards
        renderSiteCards(report.sites || []);
    }

    function prepareLink(card, site) {
        const link = card.querySelector('a');
        if (!link) return;
        if (!site.voteUrl) {
            link.replaceWith(document.createTextNode('Link not configured'));
            return;
        }
        const dialog = document.getElementById('vote-dialog');
        if (!site.embed || !dialog?.showModal) return;
        link.addEventListener('click', event => {
            if (event.ctrlKey || event.metaKey || event.shiftKey) return;
            event.preventDefault();
            dialog.querySelector('h3').textContent = site.name;
            dialog.querySelector('a').href = site.voteUrl;
            const frame = dialog.querySelector('iframe');
            frame.title = site.name;
            frame.src = site.voteUrl;
            dialog.addEventListener('close', () => frame.removeAttribute('src'), {once: true});
            dialog.showModal();
        });
    }

    // Render Site Cards
    function renderSiteCards(sites) {
        elements.sitesGrid.innerHTML = '';

        if (!sites || sites.length === 0) {
            elements.sitesGrid.innerHTML = `
                <div class="state-card" style="grid-column: 1 / -1;">
                    <p>No voting sites are currently configured.</p>
                </div>
            `;
            return;
        }

        const now = Date.now() + state.serverTimeOffset;

        sites.forEach(site => {
            const isAvailable = site.status === 'AVAILABLE';
            const card = document.createElement('div');
            card.className = `site-card ${isAvailable ? 'available' : 'cooldown'}`;
            card.dataset.siteId = site.siteId;
            card.dataset.nextEligible = site.nextEligibleTime || 0;

            let statusBadge = '';
            let cooldownBlock = '';
            let actionBtn = '';

            if (isAvailable) {
                statusBadge = `<span class="status-badge available">Ready to Vote</span>`;
                cooldownBlock = `
                    <div class="ready-notice">
                        <span>✔</span> <span>Eligible for rewards</span>
                    </div>
                `;
                actionBtn = `
                    <a href="${escapeHtml(site.voteUrl)}" target="_blank" rel="noopener noreferrer" class="btn btn-success btn-block">
                        Vote on ${escapeHtml(site.name)} ➔
                    </a>
                `;
            } else {
                statusBadge = `<span class="status-badge cooldown">Cooldown</span>`;
                const remainingMs = Math.max(0, (site.nextEligibleTime || 0) - now);
                cooldownBlock = `
                    <div class="cooldown-clock-box">
                        <span class="cooldown-label">Next Vote Available In</span>
                        <span class="cooldown-timer" data-target="${site.nextEligibleTime || 0}">
                            ${formatDuration(remainingMs)}
                        </span>
                    </div>
                `;
                actionBtn = `
                    <a href="${escapeHtml(site.voteUrl)}" target="_blank" rel="noopener noreferrer" class="btn btn-secondary btn-block">
                        Open Site Link
                    </a>
                `;
            }

            const estimateTag = site.isEstimate ? `
                <div class="estimate-tag" title="Eligibility derived from local server voting history">
                    <span>ℹ</span> <span>Estimated from voting history</span>
                </div>
            ` : '';

            card.innerHTML = `
                <div class="card-header">
                    <div>
                        <h4 class="site-title">${escapeHtml(site.name)}</h4>
                        ${estimateTag}
                    </div>
                    ${statusBadge}
                </div>
                <div class="card-body">
                    ${cooldownBlock}
                </div>
                <div class="card-footer">
                    ${actionBtn}
                </div>
            `;

            prepareLink(card, site);
            elements.sitesGrid.appendChild(card);
        });
    }

    // Render Public Dashboard
    function renderPublicDashboard(info) {
        elements.loadingState.classList.add('hidden');
        elements.personalizedDashboard.classList.add('hidden');
        elements.publicDashboard.classList.remove('hidden');

        elements.authActions.innerHTML = '';
        elements.publicSitesGrid.innerHTML = '';

        const sites = info && info.sites ? info.sites : [];
        if (sites.length === 0) {
            elements.publicSitesGrid.innerHTML = `
                <div class="state-card" style="grid-column: 1 / -1;">
                    <p>No voting sites are currently active.</p>
                </div>
            `;
            return;
        }

        sites.forEach(site => {
            const card = document.createElement('div');
            card.className = 'site-card available';
            card.innerHTML = `
                <div class="card-header">
                    <h4 class="site-title">${escapeHtml(site.name)}</h4>
                    <span class="status-badge available">Official Site</span>
                </div>
                <div class="card-body">
                    <p style="color: var(--text-secondary); font-size: 0.85rem;">Vote daily to claim rewards!</p>
                </div>
                <div class="card-footer">
                    <a href="${escapeHtml(site.voteUrl)}" target="_blank" rel="noopener noreferrer" class="btn btn-primary btn-block">
                        Vote on ${escapeHtml(site.name)} ➔
                    </a>
                </div>
            `;
            prepareLink(card, site);
            elements.publicSitesGrid.appendChild(card);
        });
    }

    // Countdown Timer Loop (updates every second)
    function startCountdownLoop() {
        if (state.countdownTimer) clearInterval(state.countdownTimer);

        state.countdownTimer = setInterval(() => {
            const now = Date.now() + state.serverTimeOffset;
            const timers = document.querySelectorAll('.cooldown-timer[data-target]');
            let anyReachedZero = false;

            timers.forEach(timerEl => {
                const target = parseInt(timerEl.dataset.target, 10);
                if (!target) return;

                const remaining = target - now;
                if (remaining <= 0) {
                    timerEl.textContent = '00:00:00';
                    anyReachedZero = true;
                } else {
                    timerEl.textContent = formatDuration(remaining);
                }
            });

            // If a countdown reached zero, refresh availability smoothly
            if (anyReachedZero) {
                loadAvailability(true);
            }
        }, 1000);
    }

    // Server-Sent Events (SSE) Live Connection
    function connectSse() {
        if (state.eventSource) {
            state.eventSource.close();
            state.eventSource = null;
        }

        try {
            const url = state.basePath + '/api/events';
            state.eventSource = new EventSource(url);

            state.eventSource.onopen = () => {
                if (elements.liveSyncBadge) {
                    elements.liveSyncBadge.style.display = 'inline-block';
                }
            };

            state.eventSource.addEventListener('vote_received', (e) => {
                try {
                    const data = JSON.parse(e.data);
                    showToast(`Vote received from ${data.siteId || 'a server list'}!`);
                    loadAvailability(true);
                    loadTop();
                } catch (err) {
                    loadAvailability(true);
                }
            });

            state.eventSource.onerror = () => {
                // Browser auto-reconnects SSE
            };
        } catch (err) {
            console.warn('SSE connection failed; falling back to periodic polling:', err);
        }
    }

    // Periodic Polling Fallback (every 30s)
    function startPollingFallback() {
        if (state.pollTimer) clearInterval(state.pollTimer);
        state.pollTimer = setInterval(() => {
            if (state.session && state.session.authenticated) {
                loadAvailability(true);
            }
        }, 30000);
    }

    // Logout Handler
    async function handleLogout() {
        try {
            await fetch(state.basePath + '/api/auth/logout', { method: 'POST' });
        } catch (ignored) {
        }
        state.session = { authenticated: false };
        if (state.eventSource) state.eventSource.close();
        renderPublicDashboard(state.publicInfo);
        showToast('You have been logged out.');
    }

    // Copy Server IP
    function setupCopyIp() {
        if (!elements.serverIpBox) return;
        elements.serverIpBox.addEventListener('click', () => {
            const ip = elements.serverIpText ? elements.serverIpText.textContent.trim() : '';
            if (!ip) return;
            navigator.clipboard.writeText(ip).then(() => {
                if (elements.copyBadge) {
                    elements.copyBadge.textContent = 'Copied!';
                    elements.copyBadge.style.background = 'var(--ready-color)';
                    elements.copyBadge.style.color = '#0c1c11';
                    setTimeout(() => {
                        elements.copyBadge.textContent = 'Copy';
                        elements.copyBadge.style.background = 'rgba(255, 255, 255, 0.1)';
                        elements.copyBadge.style.color = 'var(--text-secondary)';
                    }, 2000);
                }
                showToast(`Server IP copied: ${ip}`);
            }).catch(() => {
                showToast(`Server IP: ${ip}`);
            });
        });
    }

    function showError(msg) {
        if (elements.errorBanner && elements.errorMessage) {
            elements.errorMessage.textContent = msg;
            elements.errorBanner.classList.remove('hidden');
        }
    }

    function hideError() {
        if (elements.errorBanner) {
            elements.errorBanner.classList.add('hidden');
        }
    }

    // Top voters this month
    async function loadTop() {
        const section = document.getElementById('top-section');
        const list = document.getElementById('top-list');
        if (!section || !list) return;
        try {
            const top = await fetchJson('/api/top?period=month');
            const players = (top && top.players) || [];
            list.innerHTML = '';
            if (players.length === 0) {
                section.classList.add('hidden');
                return;
            }
            players.forEach(p => {
                const item = document.createElement('li');
                item.innerHTML = `<span class="top-name">${escapeHtml(p.name)}</span><span class="top-votes">${(p.votes || 0).toLocaleString()}</span>`;
                list.appendChild(item);
            });
            section.classList.remove('hidden');
        } catch (err) {
            section.classList.add('hidden');
        }
    }

    // Initialization
    async function init() {
        state.basePath = detectBasePath();
        setupCopyIp();

        if (elements.refreshButton) {
            elements.refreshButton.addEventListener('click', () => loadAvailability(false));
        }

        const publicInfo = await loadPublicInfo();
        const session = await checkSession();
        loadTop();
        if (window.location.hash === '#expired') {
            showToast('That link expired or was already used. Run /vote in game for a new one.', 6000);
            history.replaceState(null, '', window.location.pathname);
        }

        if (session && session.authenticated) {
            await loadAvailability();
            startCountdownLoop();
            connectSse();
            startPollingFallback();
        } else {
            renderPublicDashboard(publicInfo);
        }
    }

    // Run when DOM is ready
    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();
