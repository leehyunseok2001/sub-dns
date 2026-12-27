const AdminApp = (() => {
    const state = {
        activeTab: 'stats',
        period: 'daily',
        userPage: 0,
        domainPage: 0,
        domainQuick: 'ALL',
        ownerFilter: null,
        expandedDomainId: null,
        currentDomains: [],
        lastSyncItems: [],
        zones: [],
        maint: {
            enabled: false,
            message: '',
            expectedEnd: ''
        },
        clearMode: 'excludeCurrent',
        redis: {
            pattern: '*',
            cursor: '0',
            nextCursor: '0',
            finished: true,
            typeFilter: 'ALL',
            scanCount: 50,
            items: [],
            expandedKey: null,
            detailCache: {},
            newKeyType: 'STRING'
        },
        test: {
            meta: null,
            steps: [],
            selectedSteps: new Set(),
            hasInitializedSelection: false,
            runId: null,
            pollTimer: null,
            isRunning: false,
            lastRun: null,
            lastPlainLogs: ''
        }
    };

    let loadingCount = 0;
    let toastTimer = null;
    let domainSearchTimer = null;

    document.addEventListener('DOMContentLoaded', () => {
        bindAdminEvents();
        loadStats();
        loadZonesForFilter();
        loadStatsOverview(state.period);
        loadAuditLogs();
    });

    // --- 이벤트 바인딩 (CSP 준수: HTML 인라인 핸들러 미사용) ---
    function bindAdminEvents() {
        document.querySelectorAll('#adminTabs .tab-btn[data-tab]').forEach(btn => {
            btn.addEventListener('click', () => showTab(btn.dataset.tab));
        });

        // 통계 기간 전환
        document.querySelectorAll('#statsPeriodBtns button[data-period]').forEach(btn => {
            btn.addEventListener('click', () => {
                state.period = btn.dataset.period;
                document.querySelectorAll('#statsPeriodBtns button').forEach(b => {
                    b.classList.toggle('active', b === btn);
                });
                loadStatsOverview(state.period);
            });
        });

        // 사용자 관리 필터/정렬/검색 (읽기: 즉시 실행)
        ['userStatusFilter', 'userProviderFilter', 'userRoleFilter', 'userSort', 'userPageSize'].forEach(id => {
            document.getElementById(id)?.addEventListener('change', () => searchUsers(0));
        });
        document.getElementById('userSearchBtn')?.addEventListener('click', () => searchUsers(0));
        document.getElementById('userQuery')?.addEventListener('keydown', e => {
            if (e.key === 'Enter') searchUsers(0);
        });
        document.getElementById('userResetBtn')?.addEventListener('click', () => {
            setInputValue('userQuery', '');
            setInputValue('userStatusFilter', 'ALL');
            setInputValue('userProviderFilter', 'ALL');
            setInputValue('userRoleFilter', 'ALL');
            setInputValue('userSort', 'createdAt,desc');
            searchUsers(0);
        });

        // 도메인 빠른 상태 탭
        document.querySelectorAll('#domainQuickTabs .admin-quick-tab[data-quick]').forEach(btn => {
            btn.addEventListener('click', () => {
                state.domainQuick = btn.dataset.quick;
                state.expandedDomainId = null;
                document.querySelectorAll('#domainQuickTabs .admin-quick-tab').forEach(b => {
                    b.classList.toggle('active', b === btn);
                });
                searchDomains(0);
            });
        });

        // 도메인 슬림 툴바 (읽기: 즉시 실행)
        ['domainZoneFilter', 'domainTypeFilter', 'domainSort', 'domainPageSize'].forEach(id => {
            document.getElementById(id)?.addEventListener('change', () => {
                state.expandedDomainId = null;
                searchDomains(0);
            });
        });
        document.getElementById('domainQuery')?.addEventListener('input', () => {
            clearTimeout(domainSearchTimer);
            domainSearchTimer = setTimeout(() => {
                state.expandedDomainId = null;
                searchDomains(0);
            }, 300);
        });
        document.getElementById('domainQuery')?.addEventListener('keydown', e => {
            if (e.key === 'Enter') {
                clearTimeout(domainSearchTimer);
                state.expandedDomainId = null;
                searchDomains(0);
            }
        });
        document.getElementById('domainResetBtn')?.addEventListener('click', () => {
            clearTimeout(domainSearchTimer);
            setInputValue('domainQuery', '');
            setInputValue('domainZoneFilter', 'ALL');
            setInputValue('domainTypeFilter', 'ALL');
            setInputValue('domainSort', 'expiryDate,asc');
            state.domainQuick = 'ALL';
            state.ownerFilter = null;
            state.expandedDomainId = null;
            document.querySelectorAll('#domainQuickTabs .admin-quick-tab').forEach(b => {
                b.classList.toggle('active', b.dataset.quick === 'ALL');
            });
            loadDomainCounts();
            searchDomains(0);
        });

        // 도메인 테이블 헤더 정렬 클릭 토글
        document.querySelectorAll('.admin-dom-table th.admin-sortable[data-sort-col]').forEach(th => {
            th.addEventListener('click', () => {
                const col = th.dataset.sortCol;
                const sortEl = document.getElementById('domainSort');
                if (!sortEl) return;
                const [curKey, curDir] = sortEl.value.split(',');
                const nextDir = (curKey === col && curDir === 'asc') ? 'desc' : 'asc';
                sortEl.value = `${col},${nextDir}`;
                state.expandedDomainId = null;
                searchDomains(0);
            });
        });

        // 존 추가
        document.getElementById('zoneAddBtn')?.addEventListener('click', promptAddZone);
        document.getElementById('zoneAddInput')?.addEventListener('keydown', e => {
            if (e.key === 'Enter') promptAddZone();
        });

        // 정합성 점검 (읽기: 즉시 실행, 일괄 조치: 확인 모달 경유)
        document.getElementById('syncCheckBtn')?.addEventListener('click', checkSyncConsistency);
        document.getElementById('syncImportAllBtn')?.addEventListener('click', () => {
            const targets = state.lastSyncItems.filter(i => i.mismatchType === 'PDNS_ONLY');
            executeSyncAction('/admin/sync/import-db', targets, {
                title: '일괄 DB 귀속 확인',
                danger: false,
                summaryLines: [
                    `대상 건수: PDNS 전용 ${targets.length}건`,
                    'PowerDNS에만 존재하는 레코드를 현재 관리자 계정으로 운영 DB에 등록합니다.'
                ],
                confirmText: '일괄 실행'
            });
        });
        document.getElementById('syncDeletePdnsAllBtn')?.addEventListener('click', () => {
            const targets = state.lastSyncItems.filter(i => i.mismatchType === 'PDNS_ONLY');
            executeSyncAction('/admin/sync/delete-pdns', targets, {
                title: '일괄 PowerDNS 삭제 확인',
                danger: true,
                summaryLines: [
                    `대상 건수: PDNS 전용 ${targets.length}건`,
                    'PowerDNS에만 존재하는 레코드를 PowerDNS에서 즉시 삭제합니다.'
                ],
                confirmText: '일괄 삭제 실행'
            });
        });
        document.getElementById('syncRecreateAllBtn')?.addEventListener('click', () => {
            const targets = state.lastSyncItems.filter(i => i.mismatchType === 'DB_ONLY');
            executeSyncAction('/admin/sync/recreate-pdns?claimByAdmin=false', targets, {
                title: '일괄 PowerDNS 재등록 확인',
                danger: false,
                summaryLines: [
                    `대상 건수: DB 전용 ${targets.length}건`,
                    '운영 DB에만 존재하는 레코드를 기존 소유자 그대로 PowerDNS에 재등록합니다.'
                ],
                confirmText: '일괄 실행'
            });
        });
        document.getElementById('syncClaimRecreateAllBtn')?.addEventListener('click', () => {
            const targets = state.lastSyncItems.filter(i => i.mismatchType === 'DB_ONLY');
            executeSyncAction('/admin/sync/recreate-pdns?claimByAdmin=true', targets, {
                title: '일괄 관리자 귀속 및 재등록 확인',
                danger: false,
                summaryLines: [
                    `대상 건수: DB 전용 ${targets.length}건`,
                    '운영 DB에만 존재하는 도메인 소유권을 현재 관리자로 이전하고 PowerDNS에 재등록합니다.'
                ],
                confirmText: '일괄 실행'
            });
        });
        document.getElementById('syncDeleteAllBtn')?.addEventListener('click', () => {
            const targets = state.lastSyncItems.filter(i => i.mismatchType === 'DB_ONLY');
            executeSyncAction('/admin/sync/delete-db', targets, {
                title: '일괄 DB 삭제 확인',
                danger: true,
                summaryLines: [
                    `대상 건수: DB 전용 ${targets.length}건`,
                    '운영 DB에만 존재하는 레코드를 DB에서 삭제합니다. (남은 레코드가 없는 도메인도 함께 삭제됩니다)'
                ],
                confirmText: '일괄 삭제 실행'
            });
        });

        // 모달 오버레이 바깥 클릭 및 Escape 닫기
        document.getElementById('adminModalOverlay')?.addEventListener('click', e => {
            if (e.target && e.target.id === 'adminModalOverlay') {
                closeModal();
            }
        });
        document.addEventListener('keydown', e => {
            if (e.key === 'Escape') {
                const redisModal = document.getElementById('redisAddModal');
                if (redisModal && !redisModal.classList.contains('hidden')) {
                    closeRedisAddModal();
                    return;
                }
                const overlay = document.getElementById('adminModalOverlay');
                if (overlay && !overlay.classList.contains('hidden')) {
                    closeModal();
                }
            }
        });

        bindSystemTabEvents();
        bindRedisTabEvents();
        bindTestTabEvents();

        window.addEventListener('beforeunload', () => {
            clearTestPollTimer();
        });
    }

    // --- 공통 유틸리티 ---
    function setInputValue(id, value) {
        const el = document.getElementById(id);
        if (el) el.value = value;
    }

    function setText(id, text) {
        const el = document.getElementById(id);
        if (el) el.textContent = text;
    }

    function showLoading(show) {
        document.getElementById('loadingOverlay')?.classList.toggle('hidden', !show);
    }

    function showToast(msg, isError = false) {
        const toast = document.getElementById('adminToast');
        if (!toast) return;
        toast.textContent = msg;
        toast.classList.toggle('error', isError);
        toast.classList.remove('hidden');
        clearTimeout(toastTimer);
        toastTimer = setTimeout(() => toast.classList.add('hidden'), isError ? 4200 : 2800);
    }

    function createEl(tag, className, text) {
        const el = document.createElement(tag);
        if (className) el.className = className;
        if (text !== undefined && text !== null) el.textContent = String(text);
        return el;
    }

    function createPill(text, variant = '') {
        const cls = variant ? `admin-pill ${variant}` : 'admin-pill';
        return createEl('span', cls, text);
    }

    function statusPillVariant(status) {
        if (status === 'ACTIVE') return 'admin-pill-ok';
        if (status === 'BANNED' || status === 'EXPIRED' || status === 'DELETE_PENDING') return 'admin-pill-danger';
        if (status && status.endsWith('_PENDING')) return 'admin-pill-warn';
        return 'admin-pill-muted';
    }

    function setEmptyMessage(container, text) {
        if (!container) return;
        container.replaceChildren(createEl('div', 'admin-empty-box', text));
    }

    function formatDateOnly(value) {
        if (!value) return '-';
        const str = String(value);
        return str.length >= 10 ? str.slice(0, 10) : str;
    }

    function formatDateTime(value) {
        if (!value) return '-';
        const str = String(value).replace('T', ' ');
        return str.length >= 16 ? str.slice(0, 16) : str;
    }

    function getDaysUntil(dateStr) {
        if (!dateStr) return null;
        const parts = String(dateStr).slice(0, 10).split('-').map(Number);
        if (parts.length !== 3 || parts.some(Number.isNaN)) return null;
        const target = new Date(parts[0], parts[1] - 1, parts[2]);
        const now = new Date();
        const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
        return Math.floor((target - today) / (1000 * 60 * 60 * 24));
    }

    function clampPercent(value) {
        const n = Math.round(Number(value) || 0);
        if (n < 0) return 0;
        if (n > 100) return 100;
        return n;
    }

    function extractPageMeta(pageData, fallbackPage) {
        const pageObj = pageData?.page || pageData || {};
        const content = Array.isArray(pageData?.content) ? pageData.content : [];
        const totalElements = typeof pageObj.totalElements === 'number' ? pageObj.totalElements : content.length;
        const totalPages = typeof pageObj.totalPages === 'number' ? Math.max(1, pageObj.totalPages) : 1;
        const number = typeof pageObj.number === 'number' ? pageObj.number : fallbackPage;
        return { content, totalElements, totalPages, number };
    }

    // CSRF 토큰 쿠키 자동 첨부 API 요청
    async function apiFetch(url, options = {}) {
        const { silentLoading = false, ...restOptions } = options;
        if (!silentLoading && ++loadingCount === 1) showLoading(true);

        const rawCsrfToken = document.cookie.split('; ')
            .find(row => row.startsWith('XSRF-TOKEN='))
            ?.split('=')[1];
        const csrfToken = rawCsrfToken ? decodeURIComponent(rawCsrfToken) : null;

        const method = (restOptions.method || 'GET').toUpperCase();
        const fetchOptions = { ...restOptions };
        if (csrfToken && method !== 'GET') {
            fetchOptions.headers = {
                ...fetchOptions.headers,
                'X-XSRF-TOKEN': csrfToken
            };
        }

        try {
            const response = await fetch(url, fetchOptions);
            if (!response.ok) {
                const err = await response.json().catch(() => ({}));
                throw new Error(err.message || '요청 처리에 실패했습니다.');
            }
            return response.headers.get('content-type')?.includes('application/json')
                ? await response.json()
                : null;
        } catch (e) {
            showToast(e.message || '요청 처리에 실패했습니다.', true);
            throw e;
        } finally {
            if (!silentLoading && --loadingCount <= 0) {
                loadingCount = 0;
                showLoading(false);
            }
        }
    }

    // --- 공통 확인 모달 (모든 쓰기 작업 필수 경유) ---
    function closeModal() {
        document.getElementById('adminModalOverlay')?.classList.add('hidden');
    }

    function openWriteConfirmModal({ title, danger = false, summaryLines = [], confirmText = '확인 및 실행', onConfirm }) {
        const overlay = document.getElementById('adminModalOverlay');
        const titleEl = document.getElementById('adminModalTitle');
        const bodyEl = document.getElementById('adminModalBody');
        const actionsEl = document.getElementById('adminModalActions');
        if (!overlay || !titleEl || !bodyEl || !actionsEl) return;

        titleEl.replaceChildren(document.createTextNode(title || '작업 확인'));
        if (danger) {
            titleEl.appendChild(createPill('주의', 'admin-pill-danger'));
        }

        const summaryBox = createEl('div', danger ? 'admin-modal-summary danger' : 'admin-modal-summary');
        summaryLines.forEach(line => {
            summaryBox.appendChild(createEl('div', '', line));
        });
        const note = createEl('p', 'admin-modal-confirm-note', '위 내용으로 변경을 진행하시겠습니까?');
        bodyEl.replaceChildren(summaryBox, note);

        const cancelBtn = createEl('button', 'admin-btn', '취소');
        cancelBtn.type = 'button';
        cancelBtn.addEventListener('click', closeModal);

        const okBtn = createEl('button', danger ? 'admin-btn admin-btn-danger' : 'admin-btn admin-btn-primary', confirmText);
        okBtn.type = 'button';
        okBtn.addEventListener('click', async () => {
            closeModal();
            if (onConfirm) await onConfirm();
        });

        actionsEl.replaceChildren(cancelBtn, okBtn);
        overlay.classList.remove('hidden');
    }

    // 입력형 쓰기: 1단계 값 입력 -> 2단계 최종 확인 모달
    function openInputThenConfirmModal({
        title,
        label,
        inputType = 'text',
        initialValue = '',
        presets = [],
        placeholder = '',
        buildConfirm
    }) {
        const overlay = document.getElementById('adminModalOverlay');
        const titleEl = document.getElementById('adminModalTitle');
        const bodyEl = document.getElementById('adminModalBody');
        const actionsEl = document.getElementById('adminModalActions');
        if (!overlay || !titleEl || !bodyEl || !actionsEl) return;

        titleEl.replaceChildren(document.createTextNode(title || '값 입력'));

        const group = createEl('div', 'admin-modal-input-group');
        const labelEl = createEl('label', '', label || '');
        labelEl.htmlFor = 'adminModalField';
        group.appendChild(labelEl);

        const input = document.createElement('input');
        input.id = 'adminModalField';
        input.type = inputType;
        input.value = initialValue !== undefined && initialValue !== null ? String(initialValue) : '';
        if (placeholder) input.placeholder = placeholder;

        if (presets.length > 0) {
            const presetWrap = createEl('div', 'admin-ttl-presets');
            presets.forEach(p => {
                const pBtn = createEl('button', 'admin-btn', p.label);
                pBtn.type = 'button';
                pBtn.addEventListener('click', () => {
                    input.value = String(p.value);
                    input.focus();
                });
                presetWrap.appendChild(pBtn);
            });
            group.appendChild(presetWrap);
        }

        group.appendChild(input);
        bodyEl.replaceChildren(group);

        const proceedNext = () => {
            const val = input.value.trim();
            const cfg = buildConfirm(val);
            if (!cfg) return;
            openWriteConfirmModal(cfg);
        };

        input.addEventListener('keydown', e => {
            if (e.key === 'Enter') proceedNext();
        });

        const cancelBtn = createEl('button', 'admin-btn', '취소');
        cancelBtn.type = 'button';
        cancelBtn.addEventListener('click', closeModal);

        const nextBtn = createEl('button', 'admin-btn admin-btn-primary', '다음');
        nextBtn.type = 'button';
        nextBtn.addEventListener('click', proceedNext);

        actionsEl.replaceChildren(cancelBtn, nextBtn);
        overlay.classList.remove('hidden');
        input.focus();
    }

    // --- 고급 페이지네이션 (0-based page -> 1-based UI 표시) ---
    function renderAdvancedPagination(containerEl, currentZeroPage, totalPages, onZeroPageChange) {
        if (!containerEl) return;
        const safeTotal = Math.max(1, totalPages);
        const safeCurr = Math.min(Math.max(1, currentZeroPage + 1), safeTotal);

        const fragment = document.createDocumentFragment();
        const makeBtn = (label, targetOnePage, disabled, active = false) => {
            const btn = createEl('button', active ? 'active' : '', label);
            btn.type = 'button';
            btn.disabled = disabled;
            btn.addEventListener('click', () => onZeroPageChange(targetOnePage - 1));
            return btn;
        };

        fragment.appendChild(makeBtn('« 맨앞', 1, safeCurr === 1));
        fragment.appendChild(makeBtn('‹ 이전', safeCurr - 1, safeCurr === 1));

        const start = Math.max(1, safeCurr - 2);
        const end = Math.min(safeTotal, start + 4);
        const adjustedStart = Math.max(1, end - 4);
        for (let p = adjustedStart; p <= end; p++) {
            fragment.appendChild(makeBtn(String(p), p, false, p === safeCurr));
        }

        fragment.appendChild(makeBtn('다음 ›', safeCurr + 1, safeCurr === safeTotal));
        fragment.appendChild(makeBtn('맨뒤 »', safeTotal, safeCurr === safeTotal));

        const jumpWrap = createEl('span', 'admin-page-jump');
        const input = document.createElement('input');
        input.type = 'number';
        input.min = '1';
        input.max = String(safeTotal);
        input.value = String(safeCurr);
        input.setAttribute('aria-label', '이동할 페이지 번호');

        const goBtn = createEl('button', '', '이동');
        goBtn.type = 'button';

        const doJump = () => {
            const n = parseInt(input.value, 10);
            if (!Number.isNaN(n) && n >= 1 && n <= safeTotal) {
                onZeroPageChange(n - 1);
            } else {
                showToast(`1 ~ ${safeTotal} 사이의 페이지 번호를 입력하세요.`, true);
            }
        };

        goBtn.addEventListener('click', doJump);
        input.addEventListener('keydown', e => {
            if (e.key === 'Enter') doJump();
        });

        jumpWrap.append(
            document.createTextNode('이동'),
            input,
            document.createTextNode(`/ ${safeTotal}`),
            goBtn
        );
        fragment.appendChild(jumpWrap);
        containerEl.replaceChildren(fragment);
    }

    // --- 탭 전환 ---
    function showTab(tabName) {
        state.activeTab = tabName;
        const tabIds = ['stats', 'users', 'domains', 'zones', 'sync', 'system', 'redis', 'test'];
        tabIds.forEach(t => {
            document.getElementById(`${t}Tab`)?.classList.toggle('hidden', t !== tabName);
        });
        document.querySelectorAll('#adminTabs .tab-btn[data-tab]').forEach(btn => {
            btn.classList.toggle('active', btn.dataset.tab === tabName);
        });

        if (tabName === 'stats') {
            loadStatsOverview(state.period);
            loadAuditLogs();
        } else if (tabName === 'users') {
            searchUsers(state.userPage);
        } else if (tabName === 'domains') {
            loadDomainCounts();
            searchDomains(state.domainPage);
        } else if (tabName === 'zones') {
            loadZones();
        } else if (tabName === 'sync') {
            const syncList = document.getElementById('syncList');
            if (state.lastSyncItems.length === 0 && syncList && syncList.childElementCount === 0) {
                setEmptyMessage(syncList, '"정합성 점검 실행" 버튼을 눌러 PowerDNS와 운영 DB를 비교하세요.');
            }
        } else if (tabName === 'system') {
            loadSystemTab();
        } else if (tabName === 'redis') {
            loadRedisSummary();
            if (state.redis.items.length === 0) {
                runRedisScan(false);
            }
        } else if (tabName === 'test') {
            loadIntegrationTestMeta();
        }
    }

    // --- 상단 요약 지표 ---
    async function loadStats() {
        try {
            const data = await apiFetch('/admin/stats');
            if (!data) return;
            setText('totalUsers', String(data.totalUsers ?? 0));
            setText('todayNewUsers', `오늘 신규 +${data.todayNewUsers ?? 0}명`);
            setText('bannedUsers', String(data.bannedUsers ?? 0));
            setText('deletePendingUsers', `탈퇴대기 ${data.deletePendingUsers ?? 0}명`);
            setText('totalDomains', String(data.totalDomains ?? 0));
            setText('expiringSoonDomains', `30일 내 만료 임박 ${data.expiringSoonDomains ?? 0}건`);
            const zoneCount = data.totalZones ?? data.zones ?? 0;
            setText('totalZones', String(zoneCount));
        } catch (e) {}
    }

    // --- 탭 1: 통계 · 현황 ---
    async function loadStatsOverview(period) {
        const kpiGrid = document.getElementById('statsKpiGrid');
        const barsEl = document.getElementById('statsBars');
        const zoneDistEl = document.getElementById('statsZoneDist');
        const typeDistEl = document.getElementById('statsRecordTypeDist');

        try {
            const data = await apiFetch(`/admin/stats/overview?period=${encodeURIComponent(period)}`);
            if (!data) return;

            setText('statsChartTitle', data.title || '서비스 지표 추이');

            // KPI 5종
            if (kpiGrid) {
                const kpiFrag = document.createDocumentFragment();
                const kpis = Array.isArray(data.kpis) ? data.kpis : [];
                if (kpis.length === 0) {
                    kpiFrag.appendChild(createEl('div', 'admin-empty-box', '표시할 지표가 없습니다.'));
                } else {
                    kpis.forEach(k => {
                        const card = createEl('div', 'admin-kpi-card');
                        card.appendChild(createEl('div', 'admin-kpi-label', k.label ?? '-'));
                        card.appendChild(createEl('div', 'admin-kpi-val', k.value ?? '0'));
                        card.appendChild(createEl('div', k.down ? 'admin-kpi-delta down' : 'admin-kpi-delta', k.delta ?? ''));
                        kpiFrag.appendChild(card);
                    });
                }
                kpiGrid.replaceChildren(kpiFrag);
            }

            // 막대 차트 (차콜 그레이 + 포인트 오렌지 2색 통일)
            if (barsEl) {
                const series = Array.isArray(data.series) ? data.series : [];
                if (series.length === 0) {
                    barsEl.replaceChildren(createEl('div', 'admin-empty-box', '추이 데이터가 없습니다.'));
                } else {
                    const maxVisits = Math.max(...series.map(s => Number(s.visits) || 0), 1);
                    const maxDomains = Math.max(...series.map(s => Number(s.domains) || 0), 1);
                    const barFrag = document.createDocumentFragment();

                    series.forEach(s => {
                        const visits = Number(s.visits) || 0;
                        const domains = Number(s.domains) || 0;
                        const vPct = visits > 0 ? Math.max(8, clampPercent((visits / maxVisits) * 100)) : 2;
                        const dPct = domains > 0 ? Math.max(8, clampPercent((domains / maxDomains) * 100)) : 2;

                        const col = createEl('div', 'admin-bar-col');
                        const pair = createEl('div', 'admin-bar-pair');

                        const vBar = createEl('div', `admin-bar admin-bar-visits admin-h-${vPct}`);
                        vBar.title = `접속자: ${visits.toLocaleString()}`;

                        const dBar = createEl('div', `admin-bar admin-bar-domains admin-h-${dPct}`);
                        dBar.title = `신규 도메인: ${domains.toLocaleString()}`;

                        pair.append(vBar, dBar);
                        col.append(pair, createEl('span', 'admin-bar-label', s.label ?? ''));
                        barFrag.appendChild(col);
                    });
                    barsEl.replaceChildren(barFrag);
                }
            }

            // 존별 분포 / 레코드 타입별 분포
            renderDistribution(zoneDistEl, data.zoneDistribution, false);
            renderDistribution(typeDistEl, data.recordTypeDistribution, true);
        } catch (e) {}
    }

    function formatRecordDistName(name) {
        if (name === 'A') return 'A (IPv4)';
        if (name === 'AAAA') return 'AAAA (IPv6)';
        return name || '-';
    }

    function renderDistribution(containerEl, items, isRecordType) {
        if (!containerEl) return;
        const list = Array.isArray(items) ? items : [];
        if (list.length === 0) {
            setEmptyMessage(containerEl, '분포 데이터가 없습니다.');
            return;
        }

        const frag = document.createDocumentFragment();
        list.forEach((item, idx) => {
            const row = createEl('div', 'admin-progress-row');
            const labelRow = createEl('div', 'admin-progress-label');
            const nameText = isRecordType ? formatRecordDistName(item.name) : (item.name || '-');
            const count = Number(item.count) || 0;
            const percentVal = Number(item.percent) || 0;
            const percentDisplay = Number.isInteger(percentVal) ? String(percentVal) : percentVal.toFixed(1);

            labelRow.append(
                createEl('span', '', nameText),
                createEl('strong', '', `${count.toLocaleString()}건 (${percentDisplay}%)`)
            );

            const track = createEl('div', 'admin-progress-track');
            const fillColorClass = idx === 0 ? '' : ` admin-progress-fill-${Math.min(idx, 3)}`;
            const wPct = clampPercent(percentVal);
            const fill = createEl('div', `admin-progress-fill${fillColorClass} admin-w-${wPct}`);
            track.appendChild(fill);

            row.append(labelRow, track);
            frag.appendChild(row);
        });
        containerEl.replaceChildren(frag);
    }

    async function loadAuditLogs() {
        const tbody = document.getElementById('auditLogBody');
        if (!tbody) return;

        try {
            const logs = await apiFetch('/admin/audit-logs?limit=20');
            const list = Array.isArray(logs) ? logs : [];
            if (list.length === 0) {
                const tr = document.createElement('tr');
                const td = createEl('td', 'admin-audit-empty', '최근 관리자 작업 이력이 없습니다.');
                td.colSpan = 5;
                tr.appendChild(td);
                tbody.replaceChildren(tr);
                return;
            }

            const frag = document.createDocumentFragment();
            list.forEach(log => {
                const tr = document.createElement('tr');
                tr.appendChild(createEl('td', '', formatDateTime(log.createdAt)));
                tr.appendChild(createEl('td', '', log.adminLabel || (log.adminUserId ? `ID:${log.adminUserId}` : '-')));
                // 작업 유형 컬럼은 뱃지 없이 일반 텍스트로 표시
                tr.appendChild(createEl('td', '', log.actionType || '-'));
                tr.appendChild(createEl('td', 'word-break-all', log.target || '-'));
                tr.appendChild(createEl('td', 'word-break-all', log.detail || '-'));
                frag.appendChild(tr);
            });
            tbody.replaceChildren(frag);
        } catch (e) {}
    }

    // --- 탭 2: 사용자 관리 ---
    async function searchUsers(page = 0) {
        state.userPage = Math.max(0, page);
        const query = (document.getElementById('userQuery')?.value || '').trim();
        const status = document.getElementById('userStatusFilter')?.value || 'ALL';
        const provider = document.getElementById('userProviderFilter')?.value || 'ALL';
        const role = document.getElementById('userRoleFilter')?.value || 'ALL';
        const sort = document.getElementById('userSort')?.value || 'createdAt,desc';
        const size = document.getElementById('userPageSize')?.value || '10';

        const listEl = document.getElementById('userList');
        const paginationEl = document.getElementById('userPagination');
        setEmptyMessage(listEl, '로딩 중...');
        if (paginationEl) paginationEl.replaceChildren();

        const params = new URLSearchParams({
            query,
            status,
            provider,
            role,
            page: String(state.userPage),
            size: String(size),
            sort
        });

        try {
            const data = await apiFetch(`/admin/users?${params.toString()}`);
            const { content, totalElements, totalPages, number } = extractPageMeta(data, state.userPage);
            state.userPage = number;

            setText('userResultSummary', `검색 결과: ${totalElements.toLocaleString()}명 · ${number + 1} / ${totalPages} 페이지`);

            if (content.length === 0) {
                setEmptyMessage(listEl, '조건에 맞는 사용자가 없습니다.');
            } else {
                const frag = document.createDocumentFragment();
                content.forEach(u => {
                    const userStatus = u.status || (u.banned ? 'BANNED' : 'ACTIVE');
                    const isBanned = userStatus === 'BANNED' || Boolean(u.banned);
                    const isAdmin = Boolean(u.isAdmin ?? u.admin);
                    const ownedCount = u.ownedDomainCount ?? 0;

                    const card = createEl('div', 'admin-card');

                    const top = createEl('div', 'admin-card-top');
                    const titleGroup = createEl('div', 'admin-card-title-group');
                    titleGroup.appendChild(createEl('span', 'admin-card-title', `${u.provider}: ${u.providerId} (ID: ${u.id})`));
                    titleGroup.appendChild(createPill(userStatus, statusPillVariant(userStatus)));
                    if (isAdmin) {
                        titleGroup.appendChild(createPill('관리자'));
                    }

                    const actions = createEl('div', 'admin-actions');

                    const viewDomainsBtn = createEl('button', 'admin-btn admin-btn-info', `보유 도메인 보기 (${ownedCount})`);
                    viewDomainsBtn.type = 'button';
                    viewDomainsBtn.addEventListener('click', () => {
                        applyOwnerFilterAndOpenDomains({
                            id: u.id,
                            provider: u.provider,
                            providerId: u.providerId,
                            status: userStatus,
                            ownedDomainCount: ownedCount
                        });
                    });
                    actions.appendChild(viewDomainsBtn);

                    const limitBtn = createEl('button', 'admin-btn', `한도 수정 (${u.maxDomains})`);
                    limitBtn.type = 'button';
                    limitBtn.addEventListener('click', () => promptChangeMaxDomains(u));
                    actions.appendChild(limitBtn);

                    if (userStatus !== 'DELETE_PENDING') {
                        const banBtn = createEl(
                            'button',
                            isBanned ? 'admin-btn admin-btn-success' : 'admin-btn admin-btn-danger',
                            isBanned ? '정지 해제' : '계정 정지'
                        );
                        banBtn.type = 'button';
                        banBtn.addEventListener('click', () => promptToggleBanUser({
                            id: u.id,
                            provider: u.provider,
                            providerId: u.providerId,
                            status: userStatus,
                            ownedDomainCount: ownedCount
                        }));
                        actions.appendChild(banBtn);
                    }

                    top.append(titleGroup, actions);

                    const meta = createEl('div', 'admin-card-meta');
                    meta.appendChild(createEl('span', '', `가입일: ${formatDateOnly(u.createdAt)}`));
                    const ownedSpan = document.createElement('span');
                    ownedSpan.append(
                        document.createTextNode('보유 도메인: '),
                        createEl('strong', '', `${ownedCount} / ${u.maxDomains}`)
                    );
                    meta.appendChild(ownedSpan);

                    card.append(top, meta);
                    frag.appendChild(card);
                });
                listEl.replaceChildren(frag);
            }

            renderAdvancedPagination(paginationEl, state.userPage, totalPages, nextPage => searchUsers(nextPage));
        } catch (e) {
            setEmptyMessage(listEl, '사용자 목록을 가져오는데 실패했습니다.');
        }
    }

    function promptChangeMaxDomains(user) {
        openInputThenConfirmModal({
            title: '도메인 등록 한도 수정',
            label: `대상 유저: ${user.provider}:${user.providerId} (ID:${user.id})`,
            inputType: 'number',
            initialValue: String(user.maxDomains),
            presets: [
                { label: '5개', value: '5' },
                { label: '10개 (기본)', value: '10' },
                { label: '20개', value: '20' },
                { label: '50개', value: '50' }
            ],
            placeholder: '0 이상의 정수',
            buildConfirm: val => {
                if (!/^\d+$/.test(val)) {
                    showToast('0 이상의 정수를 입력하세요.', true);
                    return null;
                }
                const num = parseInt(val, 10);
                return {
                    title: '도메인 한도 변경 최종 확인',
                    summaryLines: [
                        `대상 유저: ${user.provider}:${user.providerId} (ID:${user.id})`,
                        `변경 내용: 최대 도메인 한도 ${user.maxDomains}개 → ${num}개`
                    ],
                    onConfirm: async () => {
                        try {
                            await apiFetch(
                                `/admin/users/${encodeURIComponent(user.id)}/maxDomains?maxDomains=${encodeURIComponent(num)}`,
                                { method: 'POST' }
                            );
                            showToast(`유저 ID:${user.id} 한도를 ${num}개로 변경했습니다.`);
                            searchUsers(state.userPage);
                            loadAuditLogs();
                        } catch (e) {}
                    }
                };
            }
        });
    }

    function promptToggleBanUser(userObj) {
        const willBan = userObj.status !== 'BANNED';
        const nextStatus = willBan ? 'BANNED' : 'ACTIVE';
        const summaryLines = [
            `대상 유저: ${userObj.provider || '-'}:${userObj.providerId || '-'} (ID:${userObj.id})`
        ];
        if (typeof userObj.ownedDomainCount === 'number') {
            summaryLines.push(`보유 도메인: ${userObj.ownedDomainCount}건`);
        }
        summaryLines.push(`상태 변경: ${userObj.status} → ${nextStatus}`);

        openWriteConfirmModal({
            title: willBan ? '사용자 계정 정지 확인' : '사용자 정지 해제 확인',
            danger: willBan,
            summaryLines,
            confirmText: willBan ? '정지 실행' : '해제 실행',
            onConfirm: async () => {
                try {
                    await apiFetch(
                        `/admin/users/${encodeURIComponent(userObj.id)}/ban?banned=${willBan}`,
                        { method: 'POST' }
                    );
                    if (state.ownerFilter && state.ownerFilter.id === userObj.id) {
                        state.ownerFilter.status = nextStatus;
                    }
                    showToast(`유저 ID:${userObj.id} 상태가 ${nextStatus}로 변경되었습니다.`);
                    loadStats();
                    loadAuditLogs();
                    if (state.activeTab === 'users') {
                        searchUsers(state.userPage);
                    } else if (state.activeTab === 'domains') {
                        renderOwnerChipBar();
                        searchDomains(state.domainPage);
                    }
                } catch (e) {}
            }
        });
    }

    function applyOwnerFilterAndOpenDomains(owner) {
        state.ownerFilter = {
            id: owner.id,
            provider: owner.provider || '-',
            providerId: owner.providerId || String(owner.id),
            status: owner.status || 'ACTIVE',
            ownedDomainCount: owner.ownedDomainCount
        };
        state.domainPage = 0;
        state.expandedDomainId = null;
        showTab('domains');
    }

    function gotoUserInUsersTab(owner) {
        setInputValue('userQuery', owner.providerId || String(owner.id));
        setInputValue('userStatusFilter', 'ALL');
        setInputValue('userProviderFilter', 'ALL');
        setInputValue('userRoleFilter', 'ALL');
        state.userPage = 0;
        showTab('users');
    }

    // --- 탭 3: 도메인 관리 ---
    async function loadDomainCounts() {
        const ownerParam = state.ownerFilter ? `?ownerId=${encodeURIComponent(state.ownerFilter.id)}` : '';
        try {
            const counts = await apiFetch(`/admin/domains/counts${ownerParam}`);
            if (!counts) return;
            setText('cntAll', String(counts.all ?? 0));
            setText('cntActive', String(counts.active ?? 0));
            setText('cntSoon', String(counts.soon30 ?? 0));
            setText('cntPending', String(counts.pending ?? 0));
            setText('cntExpired', String(counts.expired ?? 0));
            if (state.ownerFilter && typeof counts.all === 'number') {
                state.ownerFilter.ownedDomainCount = counts.all;
                renderOwnerChipBar();
            }
        } catch (e) {}
    }

    function renderOwnerChipBar() {
        const chipBar = document.getElementById('domainOwnerChip');
        const chipText = document.getElementById('domainOwnerChipText');
        const chipActions = document.getElementById('domainOwnerChipActions');
        if (!chipBar || !chipText || !chipActions) return;

        const owner = state.ownerFilter;
        if (!owner) {
            chipBar.classList.add('hidden');
            return;
        }

        chipText.replaceChildren(
            document.createTextNode('소유자 필터: '),
            createEl('strong', '', `${owner.provider}: ${owner.providerId} (ID:${owner.id})`),
            createPill(owner.status, statusPillVariant(owner.status))
        );
        if (typeof owner.ownedDomainCount === 'number') {
            chipText.appendChild(createEl('span', 'admin-chip-sub', `· 보유 ${owner.ownedDomainCount}건`));
        }

        const actionsFrag = document.createDocumentFragment();

        const gotoBtn = createEl('button', 'admin-btn', '유저 탭에서 보기');
        gotoBtn.type = 'button';
        gotoBtn.addEventListener('click', () => gotoUserInUsersTab(owner));
        actionsFrag.appendChild(gotoBtn);

        if (owner.status !== 'DELETE_PENDING') {
            const isBanned = owner.status === 'BANNED';
            const banBtn = createEl(
                'button',
                isBanned ? 'admin-btn admin-btn-success' : 'admin-btn admin-btn-danger',
                isBanned ? '소유자 정지 해제' : '소유자 정지'
            );
            banBtn.type = 'button';
            banBtn.addEventListener('click', () => promptToggleBanUser(owner));
            actionsFrag.appendChild(banBtn);
        }

        const clearBtn = createEl('button', 'admin-btn', '필터 해제');
        clearBtn.type = 'button';
        clearBtn.addEventListener('click', () => {
            state.ownerFilter = null;
            state.domainPage = 0;
            state.expandedDomainId = null;
            loadDomainCounts();
            searchDomains(0);
        });
        actionsFrag.appendChild(clearBtn);

        chipActions.replaceChildren(actionsFrag);
        chipBar.classList.remove('hidden');
    }

    function updateDomainSortIndicators() {
        const sortVal = document.getElementById('domainSort')?.value || 'expiryDate,asc';
        const [sortKey, sortDir] = sortVal.split(',');
        setText('sortIndDomain', sortKey === 'fullDomain' ? (sortDir === 'asc' ? '▲' : '▼') : '');
        setText('sortIndExpiry', sortKey === 'expiryDate' ? (sortDir === 'asc' ? '▲' : '▼') : '');
    }

    async function searchDomains(page = 0) {
        state.domainPage = Math.max(0, page);
        const query = (document.getElementById('domainQuery')?.value || '').trim();
        const zone = document.getElementById('domainZoneFilter')?.value || 'ALL';
        const recordType = document.getElementById('domainTypeFilter')?.value || 'ALL';
        const sort = document.getElementById('domainSort')?.value || 'expiryDate,asc';
        const size = document.getElementById('domainPageSize')?.value || '8';
        const hideOwnerCol = state.ownerFilter !== null;

        updateDomainSortIndicators();
        document.getElementById('ownerColHead')?.classList.toggle('hidden', hideOwnerCol);
        renderOwnerChipBar();

        const tbody = document.getElementById('domainTableBody');
        const paginationEl = document.getElementById('domainPagination');
        if (tbody) {
            const loadingTr = document.createElement('tr');
            const loadingTd = createEl('td', 'admin-td-empty', '로딩 중...');
            loadingTd.colSpan = hideOwnerCol ? 5 : 6;
            loadingTr.appendChild(loadingTd);
            tbody.replaceChildren(loadingTr);
        }
        if (paginationEl) paginationEl.replaceChildren();

        const params = new URLSearchParams({
            query,
            quick: state.domainQuick,
            zone,
            recordType,
            page: String(state.domainPage),
            size: String(size),
            sort
        });
        if (state.ownerFilter) {
            params.set('ownerId', String(state.ownerFilter.id));
        }

        try {
            const data = await apiFetch(`/admin/domains?${params.toString()}`);
            const { content, totalElements, totalPages, number } = extractPageMeta(data, state.domainPage);
            state.domainPage = number;
            state.currentDomains = content;

            setText('domainResultSummary', `총 ${totalElements.toLocaleString()}건 · ${number + 1} / ${totalPages} 페이지`);
            renderDomainTableRows();
            renderAdvancedPagination(paginationEl, state.domainPage, totalPages, nextPage => {
                state.expandedDomainId = null;
                searchDomains(nextPage);
            });
        } catch (e) {
            if (tbody) {
                const errTr = document.createElement('tr');
                const errTd = createEl('td', 'admin-td-empty', '도메인 목록을 가져오는데 실패했습니다.');
                errTd.colSpan = hideOwnerCol ? 5 : 6;
                errTr.appendChild(errTd);
                tbody.replaceChildren(errTr);
            }
        }
    }

    function renderDomainTableRows() {
        const tbody = document.getElementById('domainTableBody');
        if (!tbody) return;

        const hideOwnerCol = state.ownerFilter !== null;
        const colSpan = hideOwnerCol ? 5 : 6;
        const domains = state.currentDomains;

        if (!domains || domains.length === 0) {
            const tr = document.createElement('tr');
            const td = createEl('td', 'admin-td-empty', '조건에 맞는 도메인이 없습니다.');
            td.colSpan = colSpan;
            tr.appendChild(td);
            tbody.replaceChildren(tr);
            return;
        }

        const frag = document.createDocumentFragment();
        domains.forEach(d => {
            const isExpanded = state.expandedDomainId === d.id;
            const records = Array.isArray(d.records) ? d.records : [];
            const primaryRec = records[0] || null;
            const daysLeft = getDaysUntil(d.expiryDate);

            const tr = createEl('tr', isExpanded ? 'admin-dom-row expanded' : 'admin-dom-row');

            // 1. 도메인 컬럼
            const domainTd = document.createElement('td');
            domainTd.appendChild(createEl('div', 'admin-domain-main', d.fullDomain || '-'));
            domainTd.appendChild(createEl('div', 'admin-sub-text', `등록 ${formatDateOnly(d.createdAt)}`));
            tr.appendChild(domainTd);

            // 2. 상태 컬럼
            const statusTd = document.createElement('td');
            const domStatus = d.domainStatus || '-';
            statusTd.appendChild(createPill(domStatus, statusPillVariant(domStatus)));
            tr.appendChild(statusTd);

            // 3. 레코드 · TTL 컬럼
            const recTd = document.createElement('td');
            const recPreview = createEl('div', 'admin-rec-preview');
            const recTypeText = primaryRec ? (primaryRec.recordType || '-') : (d.recordType || '-');
            const recValText = primaryRec ? (primaryRec.content || '') : (d.content || '-');
            recPreview.appendChild(createEl('span', 'admin-type-tag', recTypeText));
            const valSpan = createEl('span', 'admin-rec-val', recValText);
            valSpan.title = recValText;
            recPreview.appendChild(valSpan);
            if (records.length > 1) {
                recPreview.appendChild(createPill(`+${records.length - 1}`));
            }
            recTd.appendChild(recPreview);
            const ttlText = primaryRec && primaryRec.ttl !== undefined && primaryRec.ttl !== null
                ? `TTL ${primaryRec.ttl}s`
                : 'TTL -';
            recTd.appendChild(createEl('div', 'admin-sub-text', ttlText));
            tr.appendChild(recTd);

            // 4. 만료일 컬럼
            const dateTd = createEl('td', 'admin-date-cell');
            dateTd.appendChild(createEl('div', 'admin-date-main', formatDateOnly(d.expiryDate)));
            if (daysLeft !== null) {
                if (daysLeft < 0) {
                    dateTd.appendChild(createEl('div', 'admin-date-danger', `${Math.abs(daysLeft)}일 경과`));
                } else if (daysLeft <= 30) {
                    dateTd.appendChild(createEl('div', 'admin-date-warn', `D-${daysLeft} 임박`));
                }
            }
            tr.appendChild(dateTd);

            // 5. 소유자 컬럼 (소유자 필터 활성화 시 숨김)
            if (!hideOwnerCol) {
                const ownerTd = document.createElement('td');
                if (d.userId !== null && d.userId !== undefined) {
                    const ownerLabel = d.provider
                        ? `${d.provider}:${d.providerId ?? d.userId}`
                        : (d.providerId ?? `ID:${d.userId}`);
                    const linkBtn = createEl('button', 'admin-owner-link', ownerLabel);
                    linkBtn.type = 'button';
                    linkBtn.title = '클릭하여 이 유저의 도메인만 보기';
                    linkBtn.addEventListener('click', e => {
                        e.stopPropagation();
                        applyOwnerFilterAndOpenDomains({
                            id: d.userId,
                            provider: d.provider || '-',
                            providerId: d.providerId || String(d.userId),
                            status: d.ownerStatus || 'ACTIVE',
                            ownedDomainCount: d.ownerDomainCount
                        });
                    });
                    ownerTd.appendChild(linkBtn);

                    const sub = createEl('div', 'admin-sub-text');
                    if (d.ownerStatus === 'BANNED') {
                        sub.append(
                            document.createTextNode(`ID:${d.userId} · `),
                            createEl('span', 'admin-sub-danger', '정지됨')
                        );
                    } else {
                        const countText = typeof d.ownerDomainCount === 'number' ? ` · 보유 ${d.ownerDomainCount}건` : '';
                        sub.textContent = `ID:${d.userId}${countText}`;
                    }
                    ownerTd.appendChild(sub);
                } else {
                    ownerTd.textContent = '-';
                }
                tr.appendChild(ownerTd);
            }

            // 6. 관리 컬럼
            const manageTd = createEl('td', 'admin-td-manage');
            const toggleBtn = createEl('button', 'admin-btn', isExpanded ? '닫기 ▲' : '관리 ▾');
            toggleBtn.type = 'button';
            manageTd.appendChild(toggleBtn);
            tr.appendChild(manageTd);

            tr.addEventListener('click', () => {
                state.expandedDomainId = isExpanded ? null : d.id;
                renderDomainTableRows();
            });

            frag.appendChild(tr);

            // 아코디언 상세 패널
            if (isExpanded) {
                frag.appendChild(buildDomainDetailRow(d, colSpan, hideOwnerCol));
            }
        });

        tbody.replaceChildren(frag);
    }

    function buildDomainDetailRow(d, colSpan, hideOwnerCol) {
        const detailTr = createEl('tr', 'admin-detail-row');
        const detailTd = document.createElement('td');
        detailTd.colSpan = colSpan;

        const panel = createEl('div', 'admin-detail-panel');

        // 좌측: DNS 레코드 및 TTL 목록
        const leftBox = document.createElement('div');
        leftBox.appendChild(createEl('div', 'admin-detail-sec-title', 'DNS 레코드 및 TTL'));

        const records = Array.isArray(d.records) ? d.records : [];
        if (records.length === 0) {
            leftBox.appendChild(createEl('div', 'admin-sub-text', '등록된 레코드가 없습니다.'));
        } else {
            const recTable = createEl('table', 'admin-rec-table');
            const recTbody = document.createElement('tbody');
            records.forEach(r => {
                const rTr = document.createElement('tr');

                const typeTd = createEl('td', 'admin-rec-col-type');
                typeTd.appendChild(createEl('span', 'admin-type-tag', r.recordType || '-'));

                const valTd = createEl('td', 'admin-rec-col-val', r.content || '');

                const ttlTd = createEl('td', 'admin-rec-col-ttl');
                const ttlVal = r.ttl !== undefined && r.ttl !== null ? r.ttl : 3600;
                ttlTd.appendChild(createEl('span', 'admin-ttl-chip', `TTL ${ttlVal}s`));

                const actTd = createEl('td', 'admin-rec-col-action');
                const ttlBtn = createEl('button', 'admin-btn', 'TTL 수정');
                ttlBtn.type = 'button';
                ttlBtn.addEventListener('click', () => promptChangeRecordTtl(d, r));
                actTd.appendChild(ttlBtn);

                rTr.append(typeTd, valTd, ttlTd, actTd);
                recTbody.appendChild(rTr);
            });
            recTable.appendChild(recTbody);
            leftBox.appendChild(recTable);
        }

        // 우측: 도메인 관리 + 소유자 빠른 조작
        const sideBox = createEl('div', 'admin-detail-side');

        const domGroup = createEl('div', 'admin-side-group');
        domGroup.appendChild(createEl('div', 'admin-detail-sec-title', '도메인 관리'));

        const domActions = createEl('div', 'admin-actions');

        const expiryBtn = createEl('button', 'admin-btn', '만료일 수정');
        expiryBtn.type = 'button';
        expiryBtn.addEventListener('click', () => promptChangeExpiryDate(d));

        const transferBtn = createEl('button', 'admin-btn', '소유권 이전');
        transferBtn.type = 'button';
        transferBtn.addEventListener('click', () => promptTransferDomain(d));

        const delBtn = createEl('button', 'admin-btn admin-btn-danger', '강제 삭제');
        delBtn.type = 'button';
        delBtn.addEventListener('click', () => promptDeleteDomain(d));

        domActions.append(expiryBtn, transferBtn, delBtn);
        domGroup.appendChild(domActions);
        sideBox.appendChild(domGroup);

        // 소유자 필터 비활성 시에만 소유자 빠른 조작 섹션 표시
        if (!hideOwnerCol && d.userId !== null && d.userId !== undefined) {
            const ownerObj = {
                id: d.userId,
                provider: d.provider || '-',
                providerId: d.providerId || String(d.userId),
                status: d.ownerStatus || 'ACTIVE',
                ownedDomainCount: d.ownerDomainCount
            };

            const ownerGroup = createEl('div', 'admin-side-group');
            ownerGroup.appendChild(createEl('div', 'admin-detail-sec-title', '소유자 빠른 조작'));

            const ownerSummary = createEl('div', 'admin-owner-summary');
            ownerSummary.append(
                createEl('strong', '', `${ownerObj.provider}: ${ownerObj.providerId}`),
                createEl('span', '', `(ID:${ownerObj.id})`),
                createPill(ownerObj.status, statusPillVariant(ownerObj.status))
            );
            ownerGroup.appendChild(ownerSummary);

            const ownerActions = createEl('div', 'admin-actions');
            const countLabel = typeof ownerObj.ownedDomainCount === 'number'
                ? `보유 도메인만 보기 (${ownerObj.ownedDomainCount})`
                : '보유 도메인만 보기';

            const filterOwnerBtn = createEl('button', 'admin-btn', countLabel);
            filterOwnerBtn.type = 'button';
            filterOwnerBtn.addEventListener('click', () => applyOwnerFilterAndOpenDomains(ownerObj));
            ownerActions.appendChild(filterOwnerBtn);

            const gotoUserBtn = createEl('button', 'admin-btn', '유저 탭에서 보기');
            gotoUserBtn.type = 'button';
            gotoUserBtn.addEventListener('click', () => gotoUserInUsersTab(ownerObj));
            ownerActions.appendChild(gotoUserBtn);

            if (ownerObj.status !== 'DELETE_PENDING') {
                const isBanned = ownerObj.status === 'BANNED';
                const banOwnerBtn = createEl(
                    'button',
                    isBanned ? 'admin-btn admin-btn-success' : 'admin-btn admin-btn-danger',
                    isBanned ? '소유자 정지 해제' : '소유자 정지'
                );
                banOwnerBtn.type = 'button';
                banOwnerBtn.addEventListener('click', () => promptToggleBanUser(ownerObj));
                ownerActions.appendChild(banOwnerBtn);
            }

            ownerGroup.appendChild(ownerActions);
            sideBox.appendChild(ownerGroup);
        }

        panel.append(leftBox, sideBox);
        detailTd.appendChild(panel);
        detailTr.appendChild(detailTd);
        return detailTr;
    }

    function promptChangeRecordTtl(domain, record) {
        if (!record || record.id === null || record.id === undefined) {
            showToast('레코드 식별자가 없어 TTL을 수정할 수 없습니다.', true);
            return;
        }
        const currentTtl = record.ttl !== undefined && record.ttl !== null ? record.ttl : 3600;
        openInputThenConfirmModal({
            title: `TTL 수정 (${domain.fullDomain} · ${record.recordType})`,
            label: `현재 TTL: ${currentTtl}초 (허용 범위: 60 ~ 86400초)`,
            inputType: 'number',
            initialValue: String(currentTtl),
            presets: [
                { label: '60초', value: '60' },
                { label: '300초', value: '300' },
                { label: '600초', value: '600' },
                { label: '1800초', value: '1800' },
                { label: '3600초', value: '3600' },
                { label: '86400초', value: '86400' }
            ],
            placeholder: '60 ~ 86400',
            buildConfirm: val => {
                if (!/^\d+$/.test(val)) {
                    showToast('TTL은 60 ~ 86400 사이의 정수로 입력하세요.', true);
                    return null;
                }
                const ttl = parseInt(val, 10);
                if (ttl < 60 || ttl > 86400) {
                    showToast('TTL은 60 ~ 86400 사이의 초 단위로 입력하세요.', true);
                    return null;
                }
                return {
                    title: '레코드 TTL 변경 최종 확인',
                    summaryLines: [
                        `대상 레코드: ${domain.fullDomain} (${record.recordType})`,
                        `레코드 값: ${record.content || '-'}`,
                        `TTL 변경: ${currentTtl}초 → ${ttl}초`
                    ],
                    onConfirm: async () => {
                        try {
                            await apiFetch(
                                `/admin/domains/${encodeURIComponent(domain.id)}/records/${encodeURIComponent(record.id)}/ttl?ttl=${encodeURIComponent(ttl)}`,
                                { method: 'POST' }
                            );
                            showToast(`${domain.fullDomain} (${record.recordType}) TTL을 ${ttl}초로 변경했습니다.`);
                            searchDomains(state.domainPage);
                            loadAuditLogs();
                        } catch (e) {}
                    }
                };
            }
        });
    }

    function promptChangeExpiryDate(domain) {
        const currentExpiry = formatDateOnly(domain.expiryDate);
        openInputThenConfirmModal({
            title: `만료일 수정 (${domain.fullDomain})`,
            label: `현재 만료일: ${currentExpiry}`,
            inputType: 'date',
            initialValue: /^\d{4}-\d{2}-\d{2}$/.test(currentExpiry) ? currentExpiry : '',
            buildConfirm: val => {
                if (!/^\d{4}-\d{2}-\d{2}$/.test(val)) {
                    showToast('YYYY-MM-DD 형식의 날짜를 선택하세요.', true);
                    return null;
                }
                return {
                    title: '도메인 만료일 변경 최종 확인',
                    summaryLines: [
                        `대상 도메인: ${domain.fullDomain}`,
                        `만료일 변경: ${currentExpiry} → ${val}`
                    ],
                    onConfirm: async () => {
                        try {
                            await apiFetch(
                                `/admin/domains/${encodeURIComponent(domain.id)}/expiry?expiryDate=${encodeURIComponent(val)}`,
                                { method: 'POST' }
                            );
                            showToast(`${domain.fullDomain} 만료일을 ${val}로 변경했습니다.`);
                            loadStats();
                            loadDomainCounts();
                            searchDomains(state.domainPage);
                            loadAuditLogs();
                        } catch (e) {}
                    }
                };
            }
        });
    }

    function promptTransferDomain(domain) {
        openInputThenConfirmModal({
            title: `소유권 이전 (${domain.fullDomain})`,
            label: `새 소유자 내부 ID (현재 소유자 ID: ${domain.userId ?? '-'})`,
            inputType: 'number',
            initialValue: '',
            placeholder: '새 소유자 User ID (숫자)',
            buildConfirm: val => {
                if (!/^\d+$/.test(val)) {
                    showToast('올바른 숫자 User ID를 입력하세요.', true);
                    return null;
                }
                const newUserId = parseInt(val, 10);
                return {
                    title: '도메인 소유권 이전 최종 확인',
                    summaryLines: [
                        `대상 도메인: ${domain.fullDomain}`,
                        `소유자 변경: ID:${domain.userId ?? '-'} → ID:${newUserId}`
                    ],
                    onConfirm: async () => {
                        try {
                            await apiFetch(
                                `/admin/domains/${encodeURIComponent(domain.id)}/transfer?newUserId=${encodeURIComponent(newUserId)}`,
                                { method: 'POST' }
                            );
                            state.expandedDomainId = null;
                            showToast(`${domain.fullDomain} 소유권을 ID:${newUserId}로 이전했습니다.`);
                            loadDomainCounts();
                            searchDomains(state.domainPage);
                            loadAuditLogs();
                        } catch (e) {}
                    }
                };
            }
        });
    }

    function promptDeleteDomain(domain) {
        const recTypes = Array.isArray(domain.records) && domain.records.length > 0
            ? domain.records.map(r => r.recordType).join(', ')
            : (domain.recordType || '-');

        openWriteConfirmModal({
            title: '도메인 강제 삭제 확인',
            danger: true,
            summaryLines: [
                `대상 도메인: ${domain.fullDomain}`,
                `포함 레코드: ${recTypes}`,
                '운영 DB 및 PowerDNS 레코드가 영구 삭제됩니다.'
            ],
            confirmText: '강제 삭제 실행',
            onConfirm: async () => {
                try {
                    await apiFetch(`/admin/domains/${encodeURIComponent(domain.id)}`, { method: 'DELETE' });
                    state.expandedDomainId = null;
                    showToast(`${domain.fullDomain} 도메인을 강제 삭제했습니다.`);
                    loadStats();
                    loadDomainCounts();
                    searchDomains(state.domainPage);
                    loadAuditLogs();
                } catch (e) {}
            }
        });
    }

    // --- 탭 4: 존 관리 ---
    async function loadZonesForFilter() {
        try {
            const zones = await apiFetch('/admin/zones');
            state.zones = Array.isArray(zones) ? zones : [];
            populateZoneFilterOptions();
        } catch (e) {}
    }

    function populateZoneFilterOptions() {
        const select = document.getElementById('domainZoneFilter');
        if (!select) return;
        const currentVal = select.value || 'ALL';
        const frag = document.createDocumentFragment();
        const allOpt = document.createElement('option');
        allOpt.value = 'ALL';
        allOpt.textContent = '모든 존';
        frag.appendChild(allOpt);

        state.zones.forEach(z => {
            if (!z || !z.name) return;
            const opt = document.createElement('option');
            opt.value = z.name;
            opt.textContent = z.name;
            frag.appendChild(opt);
        });
        select.replaceChildren(frag);
        const hasCurrent = Array.from(select.options).some(o => o.value === currentVal);
        select.value = hasCurrent ? currentVal : 'ALL';
    }

    async function loadZones() {
        const listEl = document.getElementById('zoneList');
        setEmptyMessage(listEl, '로딩 중...');
        try {
            const zones = await apiFetch('/admin/zones');
            state.zones = Array.isArray(zones) ? zones : [];
            populateZoneFilterOptions();

            if (state.zones.length === 0) {
                setEmptyMessage(listEl, '등록된 관리 존이 없습니다.');
                return;
            }

            const frag = document.createDocumentFragment();
            state.zones.forEach(z => {
                const card = createEl('div', 'admin-card');
                const top = createEl('div', 'admin-card-top');
                const titleGroup = createEl('div', 'admin-card-title-group');
                titleGroup.appendChild(createEl('span', 'admin-card-title', z.name));

                const actions = createEl('div', 'admin-actions');

                const filterBtn = createEl('button', 'admin-btn admin-btn-info', '이 존의 도메인 보기');
                filterBtn.type = 'button';
                filterBtn.addEventListener('click', () => {
                    setInputValue('domainZoneFilter', z.name);
                    state.ownerFilter = null;
                    state.domainPage = 0;
                    state.expandedDomainId = null;
                    showTab('domains');
                });

                const delBtn = createEl('button', 'admin-btn admin-btn-danger', '존 삭제');
                delBtn.type = 'button';
                delBtn.addEventListener('click', () => promptDeleteZone(z.name));

                actions.append(filterBtn, delBtn);
                top.append(titleGroup, actions);
                card.appendChild(top);
                frag.appendChild(card);
            });
            listEl.replaceChildren(frag);
        } catch (e) {
            setEmptyMessage(listEl, '존 목록을 가져오는데 실패했습니다.');
        }
    }

    function promptAddZone() {
        const input = document.getElementById('zoneAddInput');
        const zoneName = (input?.value || '').trim().toLowerCase();
        if (!zoneName) {
            showToast('추가할 존 이름을 입력하세요.', true);
            return;
        }
        openWriteConfirmModal({
            title: '새 관리 존 추가 확인',
            summaryLines: [
                `추가할 존: ${zoneName}`,
                'PowerDNS Master에 새 Zone이 생성됩니다.'
            ],
            confirmText: '존 추가 실행',
            onConfirm: async () => {
                try {
                    await apiFetch(`/admin/zones?zone=${encodeURIComponent(zoneName)}`, { method: 'POST' });
                    if (input) input.value = '';
                    showToast(`존 ${zoneName}을 추가했습니다.`);
                    loadZones();
                    loadStats();
                    loadAuditLogs();
                } catch (e) {}
            }
        });
    }

    function promptDeleteZone(zoneName) {
        openInputThenConfirmModal({
            title: `존 삭제 확인 (${zoneName})`,
            label: `'${zoneName}' 존과 소속된 모든 서브도메인이 삭제됩니다. 계속하려면 DELETE를 입력하세요.`,
            inputType: 'text',
            initialValue: '',
            placeholder: 'DELETE',
            buildConfirm: val => {
                if (val !== 'DELETE') {
                    showToast("확인을 위해 정확히 'DELETE'를 입력하세요.", true);
                    return null;
                }
                return {
                    title: '관리 존 영구 삭제 최종 확인',
                    danger: true,
                    summaryLines: [
                        `대상 존: ${zoneName}`,
                        '소속된 모든 서브도메인과 PowerDNS Zone이 삭제됩니다.'
                    ],
                    confirmText: '존 삭제 실행',
                    onConfirm: async () => {
                        try {
                            await apiFetch(
                                `/admin/deleteZone/${encodeURIComponent(zoneName)}/DELETE`,
                                { method: 'POST' }
                            );
                            showToast(`존 ${zoneName}을 삭제했습니다.`);
                            loadZones();
                            loadStats();
                            loadAuditLogs();
                        } catch (e) {}
                    }
                };
            }
        });
    }

    // --- 탭 5: PowerDNS <-> 운영 DB 정합성 점검 ---
    async function checkSyncConsistency() {
        const listEl = document.getElementById('syncList');
        const summaryEl = document.getElementById('syncSummary');
        setEmptyMessage(listEl, 'PowerDNS와 운영 DB를 비교하는 중...');
        summaryEl?.classList.add('hidden');

        try {
            const report = await apiFetch('/admin/sync/check');
            state.lastSyncItems = Array.isArray(report?.items) ? report.items : [];

            if (summaryEl && report) {
                summaryEl.textContent = `점검 존: ${report.checkedZones}개 | PDNS 전용: ${report.pdnsOnlyCount}건 | DB 전용: ${report.dbOnlyCount}건 | 값 불일치: ${report.contentMismatchCount}건`;
                summaryEl.classList.remove('hidden');
            }

            const pdnsCount = report?.pdnsOnlyCount || 0;
            const dbCount = report?.dbOnlyCount || 0;
            document.getElementById('syncImportAllBtn')?.classList.toggle('hidden', pdnsCount === 0);
            document.getElementById('syncDeletePdnsAllBtn')?.classList.toggle('hidden', pdnsCount === 0);
            document.getElementById('syncRecreateAllBtn')?.classList.toggle('hidden', dbCount === 0);
            document.getElementById('syncClaimRecreateAllBtn')?.classList.toggle('hidden', dbCount === 0);
            document.getElementById('syncDeleteAllBtn')?.classList.toggle('hidden', dbCount === 0);

            if (state.lastSyncItems.length === 0) {
                setEmptyMessage(listEl, '불일치 항목이 없습니다. PowerDNS와 운영 DB가 일치합니다.');
                return;
            }

            const frag = document.createDocumentFragment();
            state.lastSyncItems.forEach(item => {
                const card = createEl('div', 'admin-card');
                const top = createEl('div', 'admin-card-top');
                const titleGroup = createEl('div', 'admin-card-title-group');
                titleGroup.appendChild(createEl('span', 'admin-card-title', `${item.fullDomain} (${item.recordType})`));

                const badgeVariant = item.mismatchType === 'PDNS_ONLY'
                    ? ''
                    : (item.mismatchType === 'DB_ONLY' ? 'admin-pill-danger' : 'admin-pill-warn');
                const badgeLabel = item.mismatchType === 'PDNS_ONLY'
                    ? 'PDNS 전용'
                    : (item.mismatchType === 'DB_ONLY' ? 'DB 전용' : '값 불일치');
                titleGroup.appendChild(createPill(badgeLabel, badgeVariant));
                top.appendChild(titleGroup);

                const meta = createEl('div', 'admin-card-meta');
                let detailText = '';
                if (item.mismatchType === 'PDNS_ONLY') {
                    detailText = `PDNS 값: ${item.pdnsContent} (TTL: ${item.pdnsTtl ?? 3600})`;
                } else if (item.mismatchType === 'DB_ONLY') {
                    detailText = `DB 값: ${item.dbContent} (상태: ${item.dbStatus ?? '-'})`;
                } else {
                    detailText = `PDNS 값: ${item.pdnsContent} | DB 값: ${item.dbContent}`;
                }
                meta.appendChild(createEl('span', 'word-break-all', detailText));

                if (item.mismatchType !== 'PDNS_ONLY') {
                    meta.appendChild(createEl('span', '', `소유자 ID: ${item.ownerId ?? '-'} (${item.ownerProviderId ?? '-'})`));
                } else {
                    meta.appendChild(createEl('span', '', 'DB 소유자 없음'));
                }

                const actions = createEl('div', 'admin-actions');

                if (item.mismatchType === 'PDNS_ONLY' || item.mismatchType === 'CONTENT_MISMATCH') {
                    const label = item.mismatchType === 'PDNS_ONLY' ? 'DB 귀속(관리자)' : 'PDNS 값으로 DB 갱신';
                    const btn = createEl('button', 'admin-btn admin-btn-info', label);
                    btn.type = 'button';
                    btn.addEventListener('click', () => executeSyncAction('/admin/sync/import-db', [item], {
                        title: `정합성 조치 확인 (${label})`,
                        danger: false,
                        summaryLines: [
                            `대상: ${item.fullDomain} (${item.recordType})`,
                            `조치: ${label}`,
                            detailText
                        ]
                    }));
                    actions.appendChild(btn);
                }

                if (item.mismatchType === 'PDNS_ONLY') {
                    const btn = createEl('button', 'admin-btn admin-btn-danger', 'PDNS 삭제');
                    btn.type = 'button';
                    btn.addEventListener('click', () => executeSyncAction('/admin/sync/delete-pdns', [item], {
                        title: 'PowerDNS 삭제 확인',
                        danger: true,
                        summaryLines: [
                            `대상: ${item.fullDomain} (${item.recordType})`,
                            '조치: PowerDNS에서 즉시 삭제',
                            detailText
                        ],
                        confirmText: '삭제 실행'
                    }));
                    actions.appendChild(btn);
                }

                if (item.mismatchType === 'DB_ONLY' || item.mismatchType === 'CONTENT_MISMATCH') {
                    const label = item.mismatchType === 'DB_ONLY' ? 'PDNS 재등록(기존 소유자)' : 'PDNS 재등록';
                    const btn = createEl('button', 'admin-btn admin-btn-info', label);
                    btn.type = 'button';
                    btn.addEventListener('click', () => executeSyncAction('/admin/sync/recreate-pdns?claimByAdmin=false', [item], {
                        title: `정합성 조치 확인 (${label})`,
                        danger: false,
                        summaryLines: [
                            `대상: ${item.fullDomain} (${item.recordType})`,
                            `조치: ${label}`,
                            detailText
                        ]
                    }));
                    actions.appendChild(btn);
                }

                if (item.mismatchType === 'DB_ONLY') {
                    const claimBtn = createEl('button', 'admin-btn admin-btn-info', '관리자 귀속+PDNS 재등록');
                    claimBtn.type = 'button';
                    claimBtn.addEventListener('click', () => executeSyncAction('/admin/sync/recreate-pdns?claimByAdmin=true', [item], {
                        title: '관리자 귀속 및 재등록 확인',
                        danger: false,
                        summaryLines: [
                            `대상: ${item.fullDomain} (${item.recordType})`,
                            '조치: 소유권을 현재 관리자로 이전 후 PowerDNS 재등록',
                            detailText
                        ]
                    }));
                    actions.appendChild(claimBtn);

                    const delDbBtn = createEl('button', 'admin-btn admin-btn-danger', 'DB 삭제');
                    delDbBtn.type = 'button';
                    delDbBtn.addEventListener('click', () => executeSyncAction('/admin/sync/delete-db', [item], {
                        title: '운영 DB 삭제 확인',
                        danger: true,
                        summaryLines: [
                            `대상: ${item.fullDomain} (${item.recordType})`,
                            '조치: 운영 DB에서 레코드 삭제',
                            detailText
                        ],
                        confirmText: '삭제 실행'
                    }));
                    actions.appendChild(delDbBtn);
                }

                card.append(top, meta, actions);
                frag.appendChild(card);
            });
            listEl.replaceChildren(frag);
        } catch (e) {
            setEmptyMessage(listEl, '정합성 점검에 실패했습니다.');
        }
    }

    function executeSyncAction(endpoint, targetItems, modalCfg) {
        if (!targetItems || targetItems.length === 0) return;

        openWriteConfirmModal({
            title: modalCfg.title,
            danger: Boolean(modalCfg.danger),
            summaryLines: modalCfg.summaryLines || [],
            confirmText: modalCfg.confirmText || '확인 및 실행',
            onConfirm: async () => {
                try {
                    const payload = {
                        items: targetItems.map(i => ({
                            fullDomain: i.fullDomain,
                            recordType: i.recordType,
                            pdnsContent: i.pdnsContent,
                            pdnsTtl: i.pdnsTtl,
                            domainId: i.domainId,
                            recordId: i.recordId
                        }))
                    };
                    const result = await apiFetch(endpoint, {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify(payload)
                    });
                    if (result) {
                        const summaryMsg = `총 ${result.total}건 중 성공 ${result.succeeded}건, 실패 ${result.failed}건`;
                        if (result.failed > 0 && Array.isArray(result.errors) && result.errors.length > 0) {
                            showToast(`${summaryMsg} (${result.errors[0]})`, true);
                        } else {
                            showToast(summaryMsg, result.failed > 0);
                        }
                    }
                    await checkSyncConsistency();
                    loadStats();
                    loadAuditLogs();
                } catch (e) {}
            }
        });
    }

    // --- 탭 6: 시스템 관리 (서비스 점검 모드 · Redis 세션 초기화) ---
    function bindSystemTabEvents() {
        document.getElementById('sysMaintToggleBtn')?.addEventListener('click', promptToggleMaintenance);
        document.getElementById('sysMaintSaveTextBtn')?.addEventListener('click', saveMaintenanceText);
        document.getElementById('sysMaintClearEndBtn')?.addEventListener('click', () => {
            setInputValue('sysMaintExpectedEnd', '');
        });
        document.getElementById('sysGoRedisBtn')?.addEventListener('click', () => showTab('redis'));
        document.getElementById('sysRefreshSessionsBtn')?.addEventListener('click', loadSessionCount);
        document.getElementById('sysClearSessionBtn')?.addEventListener('click', promptClearSessions);

        document.querySelectorAll('#sysClearModeBtns button[data-clear-mode]').forEach(btn => {
            btn.addEventListener('click', () => {
                state.clearMode = btn.dataset.clearMode || 'excludeCurrent';
                document.querySelectorAll('#sysClearModeBtns button').forEach(b => {
                    b.classList.toggle('active', b === btn);
                });
                const desc = state.clearMode === 'excludeCurrent'
                    ? '내 세션을 유지한 채 나머지 세션을 모두 삭제합니다. (역직렬화 없이 키 단위로 삭제)'
                    : '관리자 본인 세션을 포함한 모든 Redis 세션을 삭제합니다. 실행 후 즉시 로그아웃됩니다.';
                setText('sysClearModeDesc', desc);
            });
        });
    }

    async function loadSystemTab() {
        await Promise.allSettled([
            loadMaintenanceStatus(),
            loadSessionCount(),
            loadSystemAuditLogs()
        ]);
    }

    async function loadMaintenanceStatus() {
        try {
            const data = await apiFetch('/admin/system/maintenance');
            if (!data) return;
            state.maint.enabled = Boolean(data.enabled);
            state.maint.message = data.message || '';
            state.maint.expectedEnd = data.expectedEnd || '';
            renderMaintenanceStatus();
        } catch (e) {}
    }

    function renderMaintenanceStatus() {
        const isMaint = Boolean(state.maint.enabled);
        const statusEl = document.getElementById('sysStatusVal');
        if (statusEl) {
            statusEl.textContent = isMaint ? '점검 중' : '정상';
            statusEl.classList.toggle('sys-status-maint', isMaint);
            statusEl.classList.toggle('sys-status-ok', !isMaint);
        }
        setText('sysStatusSub', isMaint ? '관리자 계정만 로그인 허용' : '전체 사용자 접근 허용');

        const badge = document.getElementById('sysMaintBadge');
        if (badge) {
            badge.textContent = isMaint ? '점검 중' : '정상 운영 중';
            badge.className = isMaint ? 'admin-pill admin-pill-warn' : 'admin-pill admin-pill-ok';
        }

        const toggleBtn = document.getElementById('sysMaintToggleBtn');
        if (toggleBtn) {
            toggleBtn.textContent = isMaint ? '점검 모드 끄기' : '점검 모드 켜기';
        }

        const clearWrap = document.getElementById('sysClearUsersWrap');
        if (clearWrap) {
            clearWrap.classList.toggle('hidden', isMaint);
        }

        setInputValue('sysMaintMessage', state.maint.message);
        setInputValue('sysMaintExpectedEnd', state.maint.expectedEnd);
    }

    function promptToggleMaintenance() {
        const nextEnabled = !state.maint.enabled;
        const message = (document.getElementById('sysMaintMessage')?.value || '').trim();
        const expectedEnd = (document.getElementById('sysMaintExpectedEnd')?.value || '').trim();
        const clearOther = nextEnabled && Boolean(document.getElementById('sysClearUsersOnMaint')?.checked);

        const summaryLines = nextEnabled
            ? [
                '서비스 상태: 정상 → 점검 중',
                '관리자 외 모든 요청은 점검 안내 페이지(/maintenance) 또는 503 JSON으로 차단됩니다.',
                clearOther ? '추가 작업: 내 세션을 제외한 기존 Redis 세션을 함께 초기화합니다.' : '기존 세션은 유지됩니다.'
            ]
            : [
                '서비스 상태: 점검 중 → 정상',
                '전체 사용자 접근이 즉시 복구됩니다.'
            ];

        openWriteConfirmModal({
            title: nextEnabled ? '서비스 점검 모드 켜기' : '서비스 점검 모드 끄기',
            danger: nextEnabled,
            summaryLines,
            confirmText: nextEnabled ? '점검 시작' : '점검 종료',
            onConfirm: async () => {
                try {
                    const res = await apiFetch('/admin/system/maintenance', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({
                            enabled: nextEnabled,
                            message,
                            expectedEnd: expectedEnd || null,
                            clearOtherSessions: clearOther
                        })
                    });
                    if (res) {
                        state.maint.enabled = Boolean(res.enabled);
                        state.maint.message = res.message || '';
                        state.maint.expectedEnd = res.expectedEnd || '';
                        renderMaintenanceStatus();
                        const cleared = Number(res.clearedSessions || 0);
                        const suffix = cleared > 0 ? ` (다른 세션 ${cleared}건 초기화)` : '';
                        showToast((nextEnabled ? '서비스 점검 모드를 켰습니다.' : '서비스 점검 모드를 껐습니다.') + suffix);
                    }
                    const clearCheck = document.getElementById('sysClearUsersOnMaint');
                    if (clearCheck) clearCheck.checked = false;
                    loadSessionCount();
                    loadSystemAuditLogs();
                } catch (e) {}
            }
        });
    }

    async function saveMaintenanceText() {
        const message = (document.getElementById('sysMaintMessage')?.value || '').trim();
        const expectedEnd = (document.getElementById('sysMaintExpectedEnd')?.value || '').trim();
        try {
            const res = await apiFetch('/admin/system/maintenance', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    enabled: state.maint.enabled,
                    message,
                    expectedEnd: expectedEnd || null,
                    clearOtherSessions: false
                })
            });
            if (res) {
                state.maint.enabled = Boolean(res.enabled);
                state.maint.message = res.message || '';
                state.maint.expectedEnd = res.expectedEnd || '';
                renderMaintenanceStatus();
                showToast('점검 안내 문구 및 예상 종료 시각을 저장했습니다.');
            }
            loadSystemAuditLogs();
        } catch (e) {}
    }

    async function loadSessionCount() {
        try {
            const data = await apiFetch('/admin/system/sessions/count');
            if (!data) return;
            const count = Number(data.activeSessions ?? 0);
            setText('sysSessionVal', String(count));
            setText('sysSessPill', `활성 ${count}건`);
            setText(
                'sysSessionSub',
                data.currentSessionIncluded ? '내 세션 포함 (Redis 저장 기준)' : 'Redis 저장 기준'
            );
        } catch (e) {}
    }

    function promptClearSessions() {
        const confirmCode = (document.getElementById('sysClearConfirmInput')?.value || '').trim();
        if (confirmCode !== 'CLEAR') {
            showToast("초기화를 실행하려면 확인란에 정확히 'CLEAR'를 입력하세요.", true);
            document.getElementById('sysClearConfirmInput')?.focus();
            return;
        }
        const excludeCurrent = state.clearMode === 'excludeCurrent';
        openWriteConfirmModal({
            title: excludeCurrent ? '다른 Redis 세션 초기화 확인' : '전체 Redis 세션 초기화 확인',
            danger: true,
            summaryLines: excludeCurrent
                ? [
                    '범위: 현재 관리자 세션을 제외한 나머지 모든 Redis 세션',
                    '분산 락·방문자 통계·시스템 설정 키는 유지됩니다.'
                ]
                : [
                    '범위: 관리자 본인 세션을 포함한 전체 spring:session:* 키',
                    '실행 즉시 본인 계정도 로그아웃되며 로그인 페이지로 이동합니다.'
                ],
            confirmText: '세션 초기화 실행',
            onConfirm: async () => {
                try {
                    const res = await apiFetch('/admin/system/sessions/clear', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ excludeCurrent, confirmCode })
                    });
                    setInputValue('sysClearConfirmInput', '');
                    if (!excludeCurrent) {
                        showToast('전체 세션을 초기화했습니다. 로그인 페이지로 이동합니다.');
                        setTimeout(() => {
                            window.location.href = '/login';
                        }, 1200);
                        return;
                    }
                    const deleted = Number(res?.deletedSessions ?? 0);
                    showToast(`다른 세션 ${deleted}건을 초기화했습니다. (내 세션 유지)`);
                    loadSessionCount();
                    loadSystemAuditLogs();
                } catch (e) {}
            }
        });
    }

    async function loadSystemAuditLogs() {
        const tbody = document.getElementById('sysAuditLogBody');
        if (!tbody) return;
        try {
            const logs = await apiFetch('/admin/audit-logs?limit=20');
            const list = Array.isArray(logs) ? logs : [];
            if (list.length === 0) {
                const tr = document.createElement('tr');
                const td = createEl('td', 'admin-audit-empty', '최근 관리자 작업 이력이 없습니다.');
                td.colSpan = 5;
                tr.appendChild(td);
                tbody.replaceChildren(tr);
                return;
            }
            const frag = document.createDocumentFragment();
            list.forEach(log => {
                const tr = document.createElement('tr');
                tr.appendChild(createEl('td', '', formatDateTime(log.createdAt)));
                tr.appendChild(createEl('td', '', log.adminLabel || (log.adminUserId ? `ID:${log.adminUserId}` : '-')));
                tr.appendChild(createEl('td', '', log.actionType || '-'));
                tr.appendChild(createEl('td', 'word-break-all', log.target || '-'));
                tr.appendChild(createEl('td', 'word-break-all', log.detail || '-'));
                frag.appendChild(tr);
            });
            tbody.replaceChildren(frag);
        } catch (e) {}
    }

    // --- 탭 7: Redis 관리 (키 탐색 · 편집) ---
    function bindRedisTabEvents() {
        document.querySelectorAll('#redisQuickTabs .admin-quick-tab[data-redis-pattern]').forEach(btn => {
            btn.addEventListener('click', () => {
                const pattern = btn.dataset.redisPattern || '*';
                state.redis.pattern = pattern;
                setInputValue('redisQuery', pattern);
                document.querySelectorAll('#redisQuickTabs .admin-quick-tab').forEach(b => {
                    b.classList.toggle('active', b === btn);
                });
                runRedisScan(false);
            });
        });

        document.getElementById('redisScanBtn')?.addEventListener('click', () => {
            state.redis.pattern = (document.getElementById('redisQuery')?.value || '*').trim() || '*';
            runRedisScan(false);
        });
        document.getElementById('redisQuery')?.addEventListener('keydown', e => {
            if (e.key === 'Enter') {
                state.redis.pattern = (e.target.value || '*').trim() || '*';
                runRedisScan(false);
            }
        });
        document.getElementById('redisTypeFilter')?.addEventListener('change', e => {
            state.redis.typeFilter = e.target.value || 'ALL';
            renderRedisTable();
        });
        document.getElementById('redisScanCount')?.addEventListener('change', e => {
            state.redis.scanCount = parseInt(e.target.value, 10) || 50;
            runRedisScan(false);
        });
        document.getElementById('redisLoadMoreBtn')?.addEventListener('click', () => {
            if (!state.redis.finished) {
                runRedisScan(true);
            }
        });

        // + 키 추가 모달
        document.getElementById('redisOpenAddBtn')?.addEventListener('click', openRedisAddModal);
        document.getElementById('redisAddCancelBtn')?.addEventListener('click', closeRedisAddModal);
        document.getElementById('redisAddModal')?.addEventListener('click', e => {
            if (e.target && e.target.id === 'redisAddModal') closeRedisAddModal();
        });
        document.querySelectorAll('#redisNewTypeBtns button[data-new-type]').forEach(btn => {
            btn.addEventListener('click', () => {
                state.redis.newKeyType = btn.dataset.newType || 'STRING';
                document.querySelectorAll('#redisNewTypeBtns button').forEach(b => {
                    b.classList.toggle('active', b === btn);
                });
                syncRedisAddTypeFields();
            });
        });
        document.querySelectorAll('#redisAddModal button[data-new-ttl]').forEach(btn => {
            btn.addEventListener('click', () => {
                setInputValue('redisNewTtl', btn.dataset.newTtl || '-1');
            });
        });
        document.getElementById('redisAddConfirmBtn')?.addEventListener('click', submitRedisAddModal);
    }

    function formatBytes(bytes) {
        if (bytes === null || bytes === undefined || Number.isNaN(Number(bytes))) return '-';
        const b = Number(bytes);
        if (b < 1024) return `${b} B`;
        if (b < 1024 * 1024) return `${(b / 1024).toFixed(1)} KB`;
        return `${(b / (1024 * 1024)).toFixed(2)} MB`;
    }

    function formatTtl(ttl) {
        const n = Number(ttl);
        if (Number.isNaN(n) || n === -1) return '영구 (-1)';
        if (n === -2) return '만료됨';
        if (n < 60) return `${n}s`;
        if (n < 3600) return `${Math.floor(n / 60)}m ${n % 60}s`;
        if (n < 86400) return `${Math.floor(n / 3600)}h ${Math.floor((n % 3600) / 60)}m`;
        return `${Math.floor(n / 86400)}d ${Math.floor((n % 86400) / 3600)}h`;
    }

    async function loadRedisSummary() {
        try {
            const data = await apiFetch('/admin/redis/summary');
            if (!data) return;
            setText('redisStatDbSize', Number(data.dbSize ?? 0).toLocaleString());
            setText('redisStatMemory', data.usedMemoryHuman || '-');
            const maxMem = data.maxMemoryHuman && data.maxMemoryBytes > 0
                ? `maxmemory ${data.maxMemoryHuman} (${Number(data.usedRatioPercent ?? 0).toFixed(1)}%)`
                : 'maxmemory 제한 없음';
            setText('redisStatMemorySub', maxMem);
            setText('redisStatPolicy', data.maxMemoryPolicy || '-');
            const rdbRaw = typeof data.rdbSave === 'string' ? data.rdbSave.trim() : '';
            const rdbLabel = (rdbRaw === '' || rdbRaw === '""' || rdbRaw === '비활성')
                ? 'RDB off'
                : (rdbRaw === '확인 불가' ? 'RDB 확인 불가' : 'RDB on');
            const aofRaw = typeof data.aofEnabled === 'string' ? data.aofEnabled.trim().toLowerCase() : '';
            const aofLabel = (aofRaw === '' || aofRaw === '확인 불가')
                ? 'AOF 확인 불가'
                : (aofRaw === 'yes' ? 'AOF on' : (aofRaw === 'no' ? 'AOF off' : `AOF ${data.aofEnabled}`));
            setText('redisStatPersist', `${rdbLabel} · ${aofLabel}`);
        } catch (e) {}
    }

    async function runRedisScan(append) {
        const cursor = append ? state.redis.nextCursor : '0';
        const pattern = state.redis.pattern || '*';
        const count = state.redis.scanCount || 50;

        if (!append) {
            state.redis.items = [];
            state.redis.expandedKey = null;
            state.redis.detailCache = {};
        }

        try {
            const params = new URLSearchParams({
                pattern,
                cursor: String(cursor),
                count: String(count)
            });
            const data = await apiFetch(`/admin/redis/keys?${params.toString()}`);
            if (!data) return;
            const incoming = Array.isArray(data.items) ? data.items : [];
            if (append) {
                const existingKeys = new Set(state.redis.items.map(i => i.key));
                incoming.forEach(item => {
                    if (!existingKeys.has(item.key)) {
                        state.redis.items.push(item);
                    }
                });
            } else {
                state.redis.items = incoming;
            }
            state.redis.cursor = data.cursor || '0';
            state.redis.nextCursor = data.nextCursor || '0';
            state.redis.finished = Boolean(data.finished);

            setText('redisStatLoaded', String(state.redis.items.length));
            setText('redisStatCursor', state.redis.finished ? 'SCAN 완료 (cursor=0)' : `SCAN cursor=${state.redis.nextCursor}`);
            document.getElementById('redisLoadMoreBtn')?.classList.toggle('hidden', state.redis.finished);
            renderRedisTable();
        } catch (e) {
            const tbody = document.getElementById('redisTableBody');
            if (tbody && !append) {
                const tr = document.createElement('tr');
                const td = createEl('td', 'redis-empty-cell', 'Redis 키 스캔에 실패했습니다.');
                td.colSpan = 5;
                tr.appendChild(td);
                tbody.replaceChildren(tr);
            }
        }
    }

    function renderRedisTable() {
        const tbody = document.getElementById('redisTableBody');
        if (!tbody) return;

        const filter = state.redis.typeFilter || 'ALL';
        const filtered = filter === 'ALL'
            ? state.redis.items
            : state.redis.items.filter(i => i.type === filter);

        setText(
            'redisResultSummary',
            `스캔 로드 ${state.redis.items.length}건 · 표시 ${filtered.length}건${state.redis.finished ? ' (스캔 완료)' : ''}`
        );

        if (filtered.length === 0) {
            const tr = document.createElement('tr');
            const td = createEl('td', 'redis-empty-cell', '현재 스캔 조건에 일치하는 Redis 키가 없습니다.');
            td.colSpan = 5;
            tr.appendChild(td);
            tbody.replaceChildren(tr);
            return;
        }

        const frag = document.createDocumentFragment();
        filtered.forEach(item => {
            const isExpanded = state.redis.expandedKey === item.key;
            const tr = createEl('tr', isExpanded ? 'admin-dom-row expanded' : 'admin-dom-row');
            tr.addEventListener('click', () => toggleRedisDetail(item.key));

            const tdKey = document.createElement('td');
            const keySpan = createEl('div', 'redis-key-name', item.key);
            tdKey.appendChild(keySpan);
            if (item.protectedKey) {
                const sub = createEl('div', 'admin-sub-text', item.readOnly ? '시스템 보호 · 읽기 전용' : '시스템 보호 키');
                tdKey.appendChild(sub);
            }

            const tdType = document.createElement('td');
            tdType.appendChild(createEl('span', 'admin-type-tag', item.type || '?'));

            const tdPrev = document.createElement('td');
            tdPrev.appendChild(createEl('div', 'redis-val-preview', item.preview || ''));

            const tdTtl = document.createElement('td');
            tdTtl.className = 'admin-date-cell';
            tdTtl.textContent = formatTtl(item.ttl);

            const tdManage = createEl('td', 'redis-td-right');
            const delBtn = createEl('button', 'admin-btn admin-btn-danger', '삭제');
            delBtn.type = 'button';
            delBtn.addEventListener('click', e => {
                e.stopPropagation();
                promptDeleteRedisKey(item.key);
            });
            tdManage.appendChild(delBtn);

            tr.append(tdKey, tdType, tdPrev, tdTtl, tdManage);
            frag.appendChild(tr);

            if (isExpanded) {
                const detail = state.redis.detailCache[item.key];
                frag.appendChild(renderRedisDetailRow(item, detail));
            }
        });
        tbody.replaceChildren(frag);
    }

    async function toggleRedisDetail(key) {
        if (state.redis.expandedKey === key) {
            state.redis.expandedKey = null;
            renderRedisTable();
            return;
        }
        state.redis.expandedKey = key;
        renderRedisTable();
        await loadRedisKeyDetail(key);
    }

    async function loadRedisKeyDetail(key) {
        try {
            const detail = await apiFetch(`/admin/redis/key?key=${encodeURIComponent(key)}`);
            if (!detail) return;
            state.redis.detailCache[key] = detail;
            const idx = state.redis.items.findIndex(i => i.key === key);
            if (idx >= 0) {
                state.redis.items[idx].ttl = detail.ttl;
                state.redis.items[idx].type = detail.type;
                state.redis.items[idx].protectedKey = Boolean(detail.protectedKey);
                state.redis.items[idx].readOnly = Boolean(detail.readOnly);
            }
            renderRedisTable();
        } catch (e) {
            state.redis.expandedKey = null;
            renderRedisTable();
        }
    }

    function removeRedisKeyFromState(key, noticeMsg) {
        state.redis.items = state.redis.items.filter(i => i.key !== key);
        delete state.redis.detailCache[key];
        if (state.redis.expandedKey === key) {
            state.redis.expandedKey = null;
        }
        setText('redisStatLoaded', String(state.redis.items.length));
        if (noticeMsg) showToast(noticeMsg);
        renderRedisTable();
        loadRedisSummary();
        if (key === 'system:maintenance') {
            loadMaintenanceStatus();
        }
    }

    function handleRedisKeyMutated(key, keyDeleted, deletedMsg, okMsg) {
        if (keyDeleted) {
            removeRedisKeyFromState(key, deletedMsg);
            return;
        }
        if (okMsg) showToast(okMsg);
        if (key === 'system:maintenance') {
            loadMaintenanceStatus();
        }
        loadRedisKeyDetail(key);
    }

    function renderRedisDetailRow(item, detail) {
        const tr = createEl('tr', 'admin-detail-row');
        const td = document.createElement('td');
        td.colSpan = 5;

        if (!detail) {
            const box = createEl('div', 'admin-empty-box', '상세 정보를 불러오는 중...');
            td.appendChild(box);
            tr.appendChild(td);
            return tr;
        }

        const panel = createEl('div', 'admin-detail-panel');
        const left = document.createElement('div');
        const readOnly = Boolean(detail.readOnly);

        if (detail.truncated) {
            left.appendChild(createEl(
                'div',
                'redis-trunc-note',
                `상위 200건만 표시됨 (전체 ${Number(detail.totalLength ?? 0).toLocaleString()}건)`
            ));
        }

        if (detail.type === 'STRING') {
            left.appendChild(createEl('div', 'admin-detail-sec-title', 'STRING 값 편집'));
            const ta = createEl('textarea', 'redis-editor-textarea');
            ta.value = detail.stringValue ?? '';
            ta.disabled = readOnly;
            left.appendChild(ta);

            const footer = createEl('div', 'redis-editor-footer');
            footer.appendChild(createEl(
                'span',
                'redis-help-sm',
                readOnly ? '보호된 읽기 전용 키는 값 편집이 제한됩니다.' : '저장 시 SET ... KEEPTTL로 기존 TTL이 유지됩니다.'
            ));
            const saveBtn = createEl('button', 'admin-btn admin-btn-primary', '값 저장 (KEEPTTL)');
            saveBtn.type = 'button';
            saveBtn.disabled = readOnly;
            saveBtn.addEventListener('click', async () => {
                try {
                    await apiFetch('/admin/redis/key/string', {
                        method: 'PUT',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ key: detail.key, value: ta.value })
                    });
                    handleRedisKeyMutated(detail.key, false, '', 'STRING 값을 저장했습니다. (TTL 유지)');
                } catch (e) {}
            });
            footer.appendChild(saveBtn);
            left.appendChild(footer);
        } else if (detail.type === 'HASH') {
            const entries = Array.isArray(detail.hashEntries) ? detail.hashEntries : [];
            left.appendChild(createEl('div', 'admin-detail-sec-title', `HASH 필드 목록 (${entries.length}개)`));
            const tbl = createEl('table', 'admin-rec-table');
            const tb = document.createElement('tbody');
            entries.forEach(entry => {
                const row = document.createElement('tr');
                row.appendChild(createEl('td', 'redis-field-name', entry.field));
                const tdVal = document.createElement('td');
                const valInput = createEl('input', 'redis-inline-input');
                valInput.type = 'text';
                if (entry.binary) {
                    tdVal.appendChild(createEl('span', 'redis-binary-badge', entry.value || '[binary]'));
                } else {
                    valInput.value = entry.value ?? '';
                    valInput.disabled = readOnly;
                    tdVal.appendChild(valInput);
                }
                const tdAct = createEl('td', 'redis-col-action');
                if (!readOnly && !entry.binary) {
                    const saveBtn = createEl('button', 'admin-btn', '저장');
                    saveBtn.type = 'button';
                    saveBtn.addEventListener('click', async () => {
                        try {
                            await apiFetch('/admin/redis/key/hash', {
                                method: 'POST',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, field: entry.field, value: valInput.value })
                            });
                            handleRedisKeyMutated(detail.key, false, '', `필드 '${entry.field}' 저장 완료`);
                        } catch (e) {}
                    });
                    const delBtn = createEl('button', 'admin-btn admin-btn-danger', '삭제');
                    delBtn.type = 'button';
                    delBtn.addEventListener('click', async () => {
                        try {
                            const res = await apiFetch('/admin/redis/key/hash/delete', {
                                method: 'POST',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, field: entry.field })
                            });
                            handleRedisKeyMutated(
                                detail.key,
                                Boolean(res?.keyDeleted),
                                '마지막 필드가 삭제되어 키가 제거되었습니다.',
                                `필드 '${entry.field}' 삭제 완료`
                            );
                        } catch (e) {}
                    });
                    const actWrap = createEl('div', 'admin-actions');
                    actWrap.append(saveBtn, delBtn);
                    tdAct.appendChild(actWrap);
                }
                row.append(tdVal, tdAct);
                tb.appendChild(row);
            });
            tbl.appendChild(tb);
            left.appendChild(tbl);

            if (!readOnly) {
                const addRow = createEl('div', 'redis-add-row');
                const fIn = createEl('input', 'redis-inline-input');
                fIn.type = 'text';
                fIn.placeholder = '새 필드명';
                const vIn = createEl('input', 'redis-inline-input');
                vIn.type = 'text';
                vIn.placeholder = '새 값';
                const addBtn = createEl('button', 'admin-btn admin-btn-primary', '필드 추가');
                addBtn.type = 'button';
                addBtn.addEventListener('click', async () => {
                    const f = fIn.value.trim();
                    if (!f) {
                        showToast('필드명을 입력하세요.', true);
                        return;
                    }
                    try {
                        await apiFetch('/admin/redis/key/hash', {
                            method: 'POST',
                            headers: { 'Content-Type': 'application/json' },
                            body: JSON.stringify({ key: detail.key, field: f, value: vIn.value })
                        });
                        handleRedisKeyMutated(detail.key, false, '', `필드 '${f}' 추가 완료`);
                    } catch (e) {}
                });
                addRow.append(fIn, vIn, addBtn);
                left.appendChild(addRow);
            }
        } else if (detail.type === 'SET') {
            const members = Array.isArray(detail.setMembers) ? detail.setMembers : [];
            left.appendChild(createEl('div', 'admin-detail-sec-title', `SET 멤버 목록 (${members.length}개)`));
            const tbl = createEl('table', 'admin-rec-table');
            const tb = document.createElement('tbody');
            members.forEach(m => {
                const row = document.createElement('tr');
                const tdVal = document.createElement('td');
                if (m.binary) {
                    tdVal.appendChild(createEl('span', 'redis-binary-badge', m.value || '[binary]'));
                } else {
                    tdVal.appendChild(createEl('span', 'redis-key-name redis-key-name-normal', m.value));
                }
                const tdAct = createEl('td', 'redis-col-action');
                if (!readOnly && !m.binary) {
                    const delBtn = createEl('button', 'admin-btn admin-btn-danger', '삭제');
                    delBtn.type = 'button';
                    delBtn.addEventListener('click', async () => {
                        try {
                            const res = await apiFetch('/admin/redis/key/set/delete', {
                                method: 'POST',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, member: m.value })
                            });
                            handleRedisKeyMutated(
                                detail.key,
                                Boolean(res?.keyDeleted),
                                '마지막 멤버가 삭제되어 키가 제거되었습니다.',
                                'SET 멤버 삭제 완료'
                            );
                        } catch (e) {}
                    });
                    tdAct.appendChild(delBtn);
                }
                row.append(tdVal, tdAct);
                tb.appendChild(row);
            });
            tbl.appendChild(tb);
            left.appendChild(tbl);

            if (!readOnly) {
                const addRow = createEl('div', 'redis-add-row');
                const mIn = createEl('input', 'redis-inline-input');
                mIn.type = 'text';
                mIn.placeholder = '새 멤버';
                const addBtn = createEl('button', 'admin-btn admin-btn-primary', '멤버 추가 (SADD)');
                addBtn.type = 'button';
                addBtn.addEventListener('click', async () => {
                    const val = mIn.value.trim();
                    if (!val) {
                        showToast('멤버 값을 입력하세요.', true);
                        return;
                    }
                    try {
                        await apiFetch('/admin/redis/key/set', {
                            method: 'POST',
                            headers: { 'Content-Type': 'application/json' },
                            body: JSON.stringify({ key: detail.key, member: val })
                        });
                        handleRedisKeyMutated(detail.key, false, '', 'SET 멤버 추가 완료');
                    } catch (e) {}
                });
                addRow.append(mIn, addBtn);
                left.appendChild(addRow);
            }
        } else if (detail.type === 'LIST') {
            const items = Array.isArray(detail.listItems) ? detail.listItems : [];
            const header = createEl('div', 'redis-list-header');
            header.appendChild(createEl('div', 'admin-detail-sec-title redis-detail-sec-title', `LIST 항목 목록 (${items.length}개)`));
            if (!readOnly) {
                const popBtns = createEl('div', 'admin-actions');
                const lpopBtn = createEl('button', 'admin-btn', 'LPOP');
                lpopBtn.type = 'button';
                lpopBtn.addEventListener('click', () => popRedisList(detail.key, 'LEFT'));
                const rpopBtn = createEl('button', 'admin-btn', 'RPOP');
                rpopBtn.type = 'button';
                rpopBtn.addEventListener('click', () => popRedisList(detail.key, 'RIGHT'));
                popBtns.append(lpopBtn, rpopBtn);
                header.appendChild(popBtns);
            }
            left.appendChild(header);

            const tbl = createEl('table', 'admin-rec-table');
            const tb = document.createElement('tbody');
            items.forEach(entry => {
                const row = document.createElement('tr');
                row.appendChild(createEl('td', 'redis-col-idx', `[${entry.index}]`));
                const tdVal = document.createElement('td');
                const vIn = createEl('input', 'redis-inline-input');
                vIn.type = 'text';
                vIn.value = entry.value ?? '';
                vIn.disabled = readOnly;
                tdVal.appendChild(vIn);

                const tdAct = createEl('td', 'redis-col-action');
                if (!readOnly) {
                    const actWrap = createEl('div', 'admin-actions');
                    const setBtn = createEl('button', 'admin-btn', '수정');
                    setBtn.type = 'button';
                    setBtn.addEventListener('click', async () => {
                        try {
                            await apiFetch('/admin/redis/key/list/set', {
                                method: 'PUT',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, index: entry.index, value: vIn.value })
                            });
                            handleRedisKeyMutated(detail.key, false, '', `LIST [${entry.index}] 수정 완료`);
                        } catch (e) {}
                    });
                    const delBtn = createEl('button', 'admin-btn admin-btn-danger', '삭제');
                    delBtn.type = 'button';
                    delBtn.addEventListener('click', async () => {
                        try {
                            const res = await apiFetch('/admin/redis/key/list/remove', {
                                method: 'POST',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, value: entry.value })
                            });
                            handleRedisKeyMutated(
                                detail.key,
                                Boolean(res?.keyDeleted),
                                '마지막 항목이 삭제되어 키가 제거되었습니다.',
                                'LIST 항목 삭제 완료 (LREM)'
                            );
                        } catch (e) {}
                    });
                    actWrap.append(setBtn, delBtn);
                    tdAct.appendChild(actWrap);
                }
                row.append(tdVal, tdAct);
                tb.appendChild(row);
            });
            tbl.appendChild(tb);
            left.appendChild(tbl);
            left.appendChild(createEl(
                'div',
                'redis-help-sm redis-help-mt',
                'Redis LIST는 인덱스 삭제 명령이 없어, 삭제 시 일치하는 첫 항목 1건을 제거하는 LREM(count=1)을 사용합니다.'
            ));

            if (!readOnly) {
                const addRow = createEl('div', 'redis-add-row');
                const newVal = createEl('input', 'redis-inline-input');
                newVal.type = 'text';
                newVal.placeholder = '추가할 항목 값';
                const lpBtn = createEl('button', 'admin-btn', 'LPUSH');
                lpBtn.type = 'button';
                lpBtn.addEventListener('click', () => pushRedisList(detail.key, newVal.value, 'LEFT'));
                const rpBtn = createEl('button', 'admin-btn admin-btn-primary', 'RPUSH');
                rpBtn.type = 'button';
                rpBtn.addEventListener('click', () => pushRedisList(detail.key, newVal.value, 'RIGHT'));
                addRow.append(newVal, lpBtn, rpBtn);
                left.appendChild(addRow);
            }
        } else if (detail.type === 'ZSET') {
            const members = Array.isArray(detail.zsetMembers) ? detail.zsetMembers : [];
            left.appendChild(createEl('div', 'admin-detail-sec-title', `ZSET 멤버 목록 (${members.length}개)`));
            const tbl = createEl('table', 'admin-rec-table');
            const tb = document.createElement('tbody');
            members.forEach(entry => {
                const row = document.createElement('tr');
                row.appendChild(createEl('td', 'redis-field-name', entry.member));
                const tdScore = createEl('td', 'redis-col-score');
                const sIn = createEl('input', 'redis-inline-input');
                sIn.type = 'number';
                sIn.step = 'any';
                sIn.value = String(entry.score ?? 0);
                sIn.disabled = readOnly;
                tdScore.appendChild(sIn);

                const tdAct = createEl('td', 'redis-col-action');
                if (!readOnly) {
                    const actWrap = createEl('div', 'admin-actions');
                    const saveBtn = createEl('button', 'admin-btn', '저장');
                    saveBtn.type = 'button';
                    saveBtn.addEventListener('click', async () => {
                        const score = Number(sIn.value);
                        if (Number.isNaN(score)) {
                            showToast('올바른 숫자 점수를 입력하세요.', true);
                            return;
                        }
                        try {
                            await apiFetch('/admin/redis/key/zset', {
                                method: 'POST',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, member: entry.member, score })
                            });
                            handleRedisKeyMutated(detail.key, false, '', `ZSET '${entry.member}' 점수 수정 완료`);
                        } catch (e) {}
                    });
                    const delBtn = createEl('button', 'admin-btn admin-btn-danger', '삭제');
                    delBtn.type = 'button';
                    delBtn.addEventListener('click', async () => {
                        try {
                            const res = await apiFetch('/admin/redis/key/zset/delete', {
                                method: 'POST',
                                headers: { 'Content-Type': 'application/json' },
                                body: JSON.stringify({ key: detail.key, member: entry.member })
                            });
                            handleRedisKeyMutated(
                                detail.key,
                                Boolean(res?.keyDeleted),
                                '마지막 멤버가 삭제되어 키가 제거되었습니다.',
                                'ZSET 멤버 삭제 완료'
                            );
                        } catch (e) {}
                    });
                    actWrap.append(saveBtn, delBtn);
                    tdAct.appendChild(actWrap);
                }
                row.append(tdScore, tdAct);
                tb.appendChild(row);
            });
            tbl.appendChild(tb);
            left.appendChild(tbl);

            if (!readOnly) {
                const addRow = createEl('div', 'redis-add-row');
                const mIn = createEl('input', 'redis-inline-input');
                mIn.type = 'text';
                mIn.placeholder = '새 멤버';
                const sIn = createEl('input', 'redis-inline-input redis-inline-score');
                sIn.type = 'number';
                sIn.step = 'any';
                sIn.value = '1';
                sIn.placeholder = '점수';
                const addBtn = createEl('button', 'admin-btn admin-btn-primary', '멤버 추가 (ZADD)');
                addBtn.type = 'button';
                addBtn.addEventListener('click', async () => {
                    const member = mIn.value.trim();
                    const score = Number(sIn.value);
                    if (!member || Number.isNaN(score)) {
                        showToast('멤버명과 숫자 점수를 입력하세요.', true);
                        return;
                    }
                    try {
                        await apiFetch('/admin/redis/key/zset', {
                            method: 'POST',
                            headers: { 'Content-Type': 'application/json' },
                            body: JSON.stringify({ key: detail.key, member, score })
                        });
                        handleRedisKeyMutated(detail.key, false, '', 'ZSET 멤버 추가 완료');
                    } catch (e) {}
                });
                addRow.append(mIn, sIn, addBtn);
                left.appendChild(addRow);
            }
        }

        // 우측 사이드: 키 정보 / TTL / 이름 변경 / 삭제
        const side = createEl('div', 'admin-detail-side');

        const infoGrp = createEl('div', 'admin-side-group');
        infoGrp.appendChild(createEl('div', 'admin-detail-sec-title redis-detail-sec-title', '키 정보 (단건 상세 조회)'));
        const kv = createEl('div', 'redis-kv-meta');
        const row1 = document.createElement('div');
        row1.append(createEl('span', '', '네임스페이스: '), document.createTextNode(detail.namespace || '기타'));
        const row2 = document.createElement('div');
        row2.append(createEl('span', '', 'MEMORY USAGE: '), document.createTextNode(formatBytes(detail.memoryBytes)));
        kv.append(row1, row2);
        infoGrp.appendChild(kv);
        if (detail.protectedNote) {
            infoGrp.appendChild(createEl('div', 'redis-note', detail.protectedNote));
        }
        side.appendChild(infoGrp);

        const ttlGrp = createEl('div', 'admin-side-group');
        ttlGrp.appendChild(createEl('div', 'admin-detail-sec-title redis-detail-sec-title', 'TTL 변경 (EXPIRE / PERSIST)'));
        const ttlRow = createEl('div', 'redis-ttl-row');
        const ttlInput = document.createElement('input');
        ttlInput.type = 'number';
        ttlInput.min = '-1';
        ttlInput.value = String(detail.ttl ?? -1);
        const ttlApplyBtn = createEl('button', 'admin-btn', '적용');
        ttlApplyBtn.type = 'button';
        ttlApplyBtn.addEventListener('click', async () => {
            const ttl = Number(ttlInput.value);
            if (Number.isNaN(ttl) || ttl === 0 || ttl < -1) {
                showToast('TTL은 -1(영구) 또는 1 이상의 정수여야 합니다.', true);
                return;
            }
            try {
                await apiFetch('/admin/redis/key/ttl', {
                    method: 'PUT',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ key: detail.key, ttl })
                });
                handleRedisKeyMutated(detail.key, false, '', ttl === -1 ? 'TTL을 영구(PERSIST)로 변경했습니다.' : `TTL을 ${ttl}초로 변경했습니다.`);
            } catch (e) {}
        });
        ttlRow.append(ttlInput, ttlApplyBtn);
        ttlGrp.appendChild(ttlRow);

        const ttlPresets = createEl('div', 'admin-ttl-presets redis-ttl-presets');
        [
            { label: '영구 (-1)', val: -1 },
            { label: '60초', val: 60 },
            { label: '30분', val: 1800 },
            { label: '24시간', val: 86400 }
        ].forEach(p => {
            const pb = createEl('button', 'admin-btn', p.label);
            pb.type = 'button';
            pb.addEventListener('click', () => {
                ttlInput.value = String(p.val);
            });
            ttlPresets.appendChild(pb);
        });
        ttlGrp.appendChild(ttlPresets);
        side.appendChild(ttlGrp);

        if (!detail.protectedKey) {
            const renGrp = createEl('div', 'admin-side-group');
            renGrp.appendChild(createEl('div', 'admin-detail-sec-title redis-detail-sec-title', '키 이름 변경 (RENAMENX)'));
            const renRow = createEl('div', 'redis-ttl-row');
            const renInput = createEl('input', 'redis-inline-input');
            renInput.type = 'text';
            renInput.value = detail.key;
            const renBtn = createEl('button', 'admin-btn', '변경');
            renBtn.type = 'button';
            renBtn.addEventListener('click', async () => {
                const newKey = renInput.value.trim();
                if (!newKey || newKey === detail.key) {
                    showToast('새 키 이름을 입력하세요.', true);
                    return;
                }
                try {
                    await apiFetch('/admin/redis/key/rename', {
                        method: 'PUT',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ key: detail.key, newKey })
                    });
                    const idx = state.redis.items.findIndex(i => i.key === detail.key);
                    if (idx >= 0) state.redis.items[idx].key = newKey;
                    delete state.redis.detailCache[detail.key];
                    state.redis.expandedKey = newKey;
                    showToast(`키 이름을 '${newKey}'로 변경했습니다.`);
                    loadRedisKeyDetail(newKey);
                } catch (e) {}
            });
            renRow.append(renInput, renBtn);
            renGrp.appendChild(renRow);
            side.appendChild(renGrp);
        }

        const delGrp = createEl('div', 'admin-side-group');
        delGrp.appendChild(createEl('div', 'admin-detail-sec-title redis-detail-sec-title', '키 삭제'));
        const delKeyBtn = createEl('button', 'admin-btn admin-btn-danger', '이 키 삭제 (UNLINK)');
        delKeyBtn.type = 'button';
        delKeyBtn.addEventListener('click', () => promptDeleteRedisKey(detail.key));
        delGrp.appendChild(delKeyBtn);
        side.appendChild(delGrp);

        panel.append(left, side);
        td.appendChild(panel);
        tr.appendChild(td);
        return tr;
    }

    async function pushRedisList(key, rawValue, direction) {
        const value = (rawValue || '').trim();
        if (!value) {
            showToast('추가할 LIST 항목 값을 입력하세요.', true);
            return;
        }
        try {
            await apiFetch('/admin/redis/key/list/push', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ key, value, direction })
            });
            handleRedisKeyMutated(key, false, '', `LIST ${direction === 'LEFT' ? 'LPUSH' : 'RPUSH'} 완료`);
        } catch (e) {}
    }

    async function popRedisList(key, direction) {
        try {
            const res = await apiFetch('/admin/redis/key/list/pop', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ key, direction })
            });
            const popped = res?.poppedValue ?? '';
            handleRedisKeyMutated(
                key,
                Boolean(res?.keyDeleted),
                `마지막 항목('${popped}')이 POP되어 키가 제거되었습니다.`,
                `${direction === 'LEFT' ? 'LPOP' : 'RPOP'} 완료: ${popped}`
            );
        } catch (e) {}
    }

    function promptDeleteRedisKey(key) {
        openWriteConfirmModal({
            title: 'Redis 키 삭제 확인',
            danger: true,
            summaryLines: [
                `대상 키: ${key}`,
                'UNLINK 명령으로 즉시 삭제되며 복구할 수 없습니다.'
            ],
            confirmText: '키 삭제 실행',
            onConfirm: async () => {
                try {
                    await apiFetch('/admin/redis/key/delete', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ key })
                    });
                    removeRedisKeyFromState(key, `키 '${key}'를 삭제했습니다.`);
                } catch (e) {}
            }
        });
    }

    // --- Redis + 키 추가 모달 ---
    function syncRedisAddTypeFields() {
        const t = state.redis.newKeyType;
        document.getElementById('redisNewValString')?.classList.toggle('hidden', t !== 'STRING');
        document.getElementById('redisNewValHash')?.classList.toggle('hidden', t !== 'HASH');
        document.getElementById('redisNewValList')?.classList.toggle('hidden', t !== 'SET' && t !== 'LIST');
        document.getElementById('redisNewValZset')?.classList.toggle('hidden', t !== 'ZSET');
    }

    function openRedisAddModal() {
        setInputValue('redisNewKey', '');
        setInputValue('redisNewTtl', '-1');
        setInputValue('redisNewStringVal', '');
        setInputValue('redisNewHashField', '');
        setInputValue('redisNewHashVal', '');
        setInputValue('redisNewListVal', '');
        setInputValue('redisNewZsetMember', '');
        setInputValue('redisNewZsetScore', '1');
        state.redis.newKeyType = 'STRING';
        document.querySelectorAll('#redisNewTypeBtns button').forEach(b => {
            b.classList.toggle('active', b.dataset.newType === 'STRING');
        });
        syncRedisAddTypeFields();
        document.getElementById('redisAddModal')?.classList.remove('hidden');
        document.getElementById('redisNewKey')?.focus();
    }

    function closeRedisAddModal() {
        document.getElementById('redisAddModal')?.classList.add('hidden');
    }

    async function submitRedisAddModal() {
        const key = (document.getElementById('redisNewKey')?.value || '').trim();
        const type = state.redis.newKeyType || 'STRING';
        const ttl = Number(document.getElementById('redisNewTtl')?.value ?? -1);

        if (!key) {
            showToast('키 이름을 입력하세요.', true);
            return;
        }
        if (Number.isNaN(ttl) || ttl === 0 || ttl < -1) {
            showToast('TTL은 -1(영구) 또는 1 이상의 정수여야 합니다.', true);
            return;
        }

        const payload = { key, type, ttl };
        if (type === 'STRING') {
            payload.stringValue = document.getElementById('redisNewStringVal')?.value ?? '';
        } else if (type === 'HASH') {
            const f = (document.getElementById('redisNewHashField')?.value || '').trim();
            const v = document.getElementById('redisNewHashVal')?.value ?? '';
            if (!f) {
                showToast('HASH 초기 필드명을 입력하세요.', true);
                return;
            }
            payload.hashField = f;
            payload.hashValue = v;
        } else if (type === 'SET' || type === 'LIST') {
            const items = (document.getElementById('redisNewListVal')?.value || '')
                .split(/\r?\n/)
                .map(s => s.trim())
                .filter(Boolean);
            if (items.length === 0) {
                showToast(`${type} 초기 항목을 최소 1개 입력하세요.`, true);
                return;
            }
            payload.items = items;
        } else if (type === 'ZSET') {
            const m = (document.getElementById('redisNewZsetMember')?.value || '').trim();
            const s = Number(document.getElementById('redisNewZsetScore')?.value);
            if (!m || Number.isNaN(s)) {
                showToast('ZSET 초기 멤버명과 숫자 점수를 입력하세요.', true);
                return;
            }
            payload.zsetMember = m;
            payload.zsetScore = s;
        }

        try {
            await apiFetch('/admin/redis/key', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(payload)
            });
            closeRedisAddModal();
            showToast(`Redis 키 '${key}' (${type})를 추가했습니다.`);
            state.redis.pattern = '*';
            state.redis.typeFilter = 'ALL';
            setInputValue('redisQuery', '*');
            setInputValue('redisTypeFilter', 'ALL');
            document.querySelectorAll('#redisQuickTabs .admin-quick-tab').forEach(b => {
                b.classList.toggle('active', b.dataset.redisPattern === '*');
            });
            loadRedisSummary();
            await runRedisScan(false);
        } catch (e) {}
    }

    // --- 탭 8: 통합 테스트 (운영 환경 진단) ---
    function clearTestPollTimer() {
        if (state.test.pollTimer) {
            clearTimeout(state.test.pollTimer);
            state.test.pollTimer = null;
        }
    }

    function bindTestTabEvents() {
        document.getElementById('testZoneSelect')?.addEventListener('change', e => {
            if (!state.test.isRunning && !state.test.lastRun) {
                const z = e.target.value || '-';
                setText('testStatusSub', `대상 존: ${z}`);
            }
        });

        document.getElementById('testCheckAll')?.addEventListener('change', e => {
            if (state.test.isRunning) return;
            const checked = Boolean(e.target.checked);
            state.test.selectedSteps.clear();
            if (checked) {
                state.test.steps.forEach(s => state.test.selectedSteps.add(s.stepNumber));
            }
            syncTestCheckboxesFromState();
            updateTestSelectionKpi();
        });

        document.getElementById('testSelectSafeBtn')?.addEventListener('click', () => {
            if (state.test.isRunning) return;
            state.test.selectedSteps.clear();
            state.test.steps.forEach(s => {
                if (s.safePreset) state.test.selectedSteps.add(s.stepNumber);
            });
            syncTestCheckboxesFromState();
            updateTestSelectionKpi();
            showToast('안전 프리셋(스케줄러 배치 제외)을 선택했습니다.');
        });

        document.getElementById('testRunSelectedBtn')?.addEventListener('click', () => {
            const selected = getSortedSelectedTestSteps();
            confirmAndStartIntegrationTest(selected);
        });

        document.getElementById('testRunAllBtn')?.addEventListener('click', () => {
            const allSteps = state.test.steps.map(s => s.stepNumber).sort((a, b) => a - b);
            if (allSteps.length === 0) {
                showToast('실행할 시나리오 메타 정보가 없습니다.', true);
                return;
            }
            state.test.selectedSteps = new Set(allSteps);
            syncTestCheckboxesFromState();
            updateTestSelectionKpi();
            confirmAndStartIntegrationTest(allSteps);
        });

        document.getElementById('testCopyLogBtn')?.addEventListener('click', copyIntegrationTestLogs);
        document.getElementById('testResetBtn')?.addEventListener('click', resetIntegrationTestView);
        document.getElementById('testCleanupOrphansBtn')?.addEventListener('click', promptCleanupOrphanTestUsers);
    }

    function getSortedSelectedTestSteps() {
        return Array.from(state.test.selectedSteps).sort((a, b) => a - b);
    }

    function syncTestCheckboxesFromState() {
        document.querySelectorAll('#testStepTableBody input[data-step-check]').forEach(chk => {
            const num = Number(chk.dataset.stepCheck);
            chk.checked = state.test.selectedSteps.has(num);
        });
        const checkAll = document.getElementById('testCheckAll');
        if (checkAll) {
            const total = state.test.steps.length;
            const selected = state.test.selectedSteps.size;
            checkAll.checked = total > 0 && selected === total;
            checkAll.indeterminate = selected > 0 && selected < total;
        }
    }

    function updateTestSelectionKpi() {
        const total = state.test.steps.length;
        const selected = state.test.selectedSteps.size;
        setText('testSelectedCount', `${selected} / ${total}`);
        const hasBatch = state.test.steps.some(
            s => s.category === 'SCHEDULER_BATCH' && state.test.selectedSteps.has(s.stepNumber)
        );
        if (selected === 0) {
            setText('testSelectedSub', '선택된 시나리오 없음');
        } else if (hasBatch) {
            setText('testSelectedSub', '스케줄러 배치 호출 포함');
        } else {
            setText('testSelectedSub', '안전 시나리오만 선택됨');
        }
    }

    function setTestRunningUi(running) {
        state.test.isRunning = running;
        ['testRunSelectedBtn', 'testRunAllBtn', 'testSelectSafeBtn', 'testZoneSelect', 'testCheckAll', 'testResetBtn', 'testCleanupOrphansBtn'].forEach(id => {
            const el = document.getElementById(id);
            if (el) el.disabled = running;
        });
        document.querySelectorAll('#testStepTableBody input[data-step-check]').forEach(chk => {
            chk.disabled = running;
        });
    }

    function renderTestOrphanBanner(count) {
        const bar = document.getElementById('testOrphanBar');
        if (!bar) return;
        const num = Number(count) || 0;
        if (num > 0) {
            setText('testOrphanText', `이전 실행에서 정리되지 않은 임시 계정(test_provider)이 ${num}건 감지되었습니다.`);
            bar.classList.remove('hidden');
        } else {
            bar.classList.add('hidden');
        }
    }

    function testCategoryPillVariant(category) {
        if (category === 'SAFE') return 'admin-pill-ok';
        if (category === 'SCHEDULER_BATCH') return 'admin-pill-warn';
        return '';
    }

    function renderTestZones(zones, defaultZone) {
        const select = document.getElementById('testZoneSelect');
        if (!select) return;
        const list = Array.isArray(zones) ? zones : [];
        if (list.length === 0) {
            const opt = createEl('option', '', '사용 가능한 존 없음');
            opt.value = '';
            opt.disabled = true;
            opt.selected = true;
            select.replaceChildren(opt);
            if (!state.test.lastRun) setText('testStatusSub', '대상 존: -');
            return;
        }

        const prevSelected = select.value;
        const frag = document.createDocumentFragment();
        let chosen = '';

        list.forEach(z => {
            const name = z?.name || '';
            const opt = document.createElement('option');
            opt.value = name;
            let suffix = '';
            if (!z.expiryConfigured) {
                suffix = ' (만료일 미등록)';
            } else if (!z.selectable) {
                suffix = ' (선택 불가)';
            }
            opt.textContent = `존: ${name}${suffix}`;
            opt.disabled = !z.selectable;
            if (!chosen && z.selectable) chosen = name;
            frag.appendChild(opt);
        });

        select.replaceChildren(frag);
        const canKeepPrev = prevSelected && list.some(z => z.name === prevSelected && z.selectable);
        const canUseDefault = defaultZone && list.some(z => z.name === defaultZone && z.selectable);
        select.value = canKeepPrev ? prevSelected : (canUseDefault ? defaultZone : chosen);

        if (!state.test.lastRun) {
            setText('testStatusSub', `대상 존: ${select.value || '-'}`);
        }
    }

    function renderTestStepTable(steps) {
        const tbody = document.getElementById('testStepTableBody');
        if (!tbody) return;
        const list = Array.isArray(steps) ? steps : [];
        if (list.length === 0) {
            const tr = document.createElement('tr');
            const td = createEl('td', 'test-step-empty', '시나리오 메타 정보가 없습니다.');
            td.colSpan = 6;
            tr.appendChild(td);
            tbody.replaceChildren(tr);
            return;
        }

        const frag = document.createDocumentFragment();
        list.forEach(s => {
            const num = Number(s.stepNumber);
            const tr = document.createElement('tr');
            tr.dataset.stepRow = String(num);

            const tdChk = document.createElement('td');
            const chk = document.createElement('input');
            chk.type = 'checkbox';
            chk.dataset.stepCheck = String(num);
            chk.value = String(num);
            chk.checked = state.test.selectedSteps.has(num);
            chk.disabled = state.test.isRunning;
            chk.setAttribute('aria-label', `${num}번 시나리오 선택`);
            chk.addEventListener('change', () => {
                if (chk.checked) {
                    state.test.selectedSteps.add(num);
                } else {
                    state.test.selectedSteps.delete(num);
                }
                syncTestCheckboxesFromState();
                updateTestSelectionKpi();
            });
            tdChk.appendChild(chk);

            const tdNum = createEl('td', 'test-step-num', String(num).padStart(2, '0'));
            const tdName = createEl('td', 'test-step-name', s.name || '-');
            const tdDesc = createEl('td', 'test-step-desc col-desc', s.description || '');

            const tdCat = document.createElement('td');
            tdCat.appendChild(createPill(s.categoryLabel || s.category || '-', testCategoryPillVariant(s.category)));

            const tdStatus = document.createElement('td');
            const statusPill = createPill('대기', 'admin-pill-muted');
            statusPill.dataset.stepStatus = String(num);
            tdStatus.appendChild(statusPill);

            tr.append(tdChk, tdNum, tdName, tdDesc, tdCat, tdStatus);
            tr.addEventListener('click', e => {
                if (state.test.isRunning) return;
                if (e.target === chk) return;
                chk.checked = !chk.checked;
                chk.dispatchEvent(new Event('change'));
            });
            frag.appendChild(tr);
        });

        tbody.replaceChildren(frag);
        syncTestCheckboxesFromState();
        updateTestSelectionKpi();
    }

    async function loadIntegrationTestMeta(options = {}) {
        const { silentLoading = false } = options;
        try {
            const meta = await apiFetch('/admin/integration-tests/meta', { silentLoading });
            if (!meta) return;

            state.test.meta = meta;
            state.test.steps = Array.isArray(meta.steps) ? meta.steps : [];

            if (!state.test.hasInitializedSelection) {
                state.test.selectedSteps.clear();
                state.test.steps.forEach(s => {
                    if (s.defaultChecked) state.test.selectedSteps.add(Number(s.stepNumber));
                });
                state.test.hasInitializedSelection = true;
            } else {
                const validNums = new Set(state.test.steps.map(s => Number(s.stepNumber)));
                state.test.selectedSteps = new Set(
                    Array.from(state.test.selectedSteps).filter(n => validNums.has(n))
                );
            }

            renderTestZones(meta.zones, meta.defaultZone);
            renderTestStepTable(state.test.steps);
            renderTestOrphanBanner(meta.orphanTestUserCount);

            if (state.test.lastRun) {
                applyIntegrationTestRun(state.test.lastRun);
            }

            if (meta.activeRunId && !state.test.pollTimer) {
                resumeIntegrationTestPolling(meta.activeRunId);
            }
        } catch (e) {}
    }

    function confirmAndStartIntegrationTest(stepNumbers) {
        if (state.test.isRunning) {
            showToast('이미 통합 테스트가 실행 중입니다.', true);
            return;
        }
        const zone = document.getElementById('testZoneSelect')?.value || '';
        if (!zone) {
            showToast('테스트 대상 존을 선택하세요.', true);
            return;
        }
        if (!Array.isArray(stepNumbers) || stepNumbers.length === 0) {
            showToast('실행할 시나리오를 최소 1개 이상 선택하세요.', true);
            return;
        }

        const includesScheduler = stepNumbers.includes(6);
        const summaryLines = [
            `대상 존: ${zone}`,
            `선택 시나리오: ${stepNumbers.map(n => String(n).padStart(2, '0')).join(', ')}번 (${stepNumbers.length}개)`,
            '임시 계정(test_provider)과 테스트 도메인은 종료 시 자동 정리됩니다.'
        ];
        if (includesScheduler) {
            summaryLines.push('6번 스케줄러 배치는 실제 만료·Pending 도메인도 함께 처리합니다.');
        }

        openWriteConfirmModal({
            title: includesScheduler ? '통합 테스트 실행 확인 (배치 포함)' : '통합 테스트 실행 확인',
            danger: includesScheduler,
            summaryLines,
            confirmText: '테스트 실행',
            onConfirm: () => startIntegrationTestRun(zone, stepNumbers)
        });
    }

    async function startIntegrationTestRun(zone, steps) {
        clearTestPollTimer();
        setTestRunningUi(true);
        try {
            const run = await apiFetch('/admin/integration-tests/runs', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ zone, steps })
            });
            if (!run || !run.runId) {
                setTestRunningUi(false);
                showToast('테스트 실행 ID를 받지 못했습니다.', true);
                return;
            }
            state.test.runId = run.runId;
            applyIntegrationTestRun(run);
            if (run.status === 'RUNNING') {
                scheduleTestPoll(run.runId);
            } else {
                finishIntegrationTestRun(run);
            }
        } catch (e) {
            setTestRunningUi(false);
        }
    }

    function resumeIntegrationTestPolling(runId) {
        clearTestPollTimer();
        state.test.runId = runId;
        pollIntegrationTestRun(runId);
    }

    function scheduleTestPoll(runId) {
        clearTestPollTimer();
        state.test.pollTimer = setTimeout(() => pollIntegrationTestRun(runId), 600);
    }

    async function pollIntegrationTestRun(runId) {
        try {
            const run = await apiFetch(`/admin/integration-tests/runs/${encodeURIComponent(runId)}`, {
                silentLoading: true
            });
            if (!run) {
                clearTestPollTimer();
                setTestRunningUi(false);
                return;
            }
            applyIntegrationTestRun(run);
            if (run.status === 'RUNNING') {
                setTestRunningUi(true);
                scheduleTestPoll(runId);
            } else {
                finishIntegrationTestRun(run);
            }
        } catch (e) {
            clearTestPollTimer();
            setTestRunningUi(false);
        }
    }

    function finishIntegrationTestRun(run) {
        clearTestPollTimer();
        setTestRunningUi(false);
        const ok = run.status === 'PASSED';
        showToast(
            ok
                ? `통합 테스트가 완료되었습니다. (통과 ${run.passedChecks ?? 0}/${run.totalChecks ?? 0})`
                : `통합 테스트가 ${run.status || 'FAILED'} 상태로 종료되었습니다. (실패 ${run.failedChecks ?? 0}건)`,
            !ok
        );
        loadStats();
        loadAuditLogs();
        loadIntegrationTestMeta({ silentLoading: true });
    }

    function setStepBadgeState(stepNumber, status) {
        const badge = document.querySelector(`[data-step-status="${stepNumber}"]`);
        const row = document.querySelector(`tr[data-step-row="${stepNumber}"]`);
        if (row) row.classList.toggle('is-running', status === 'RUNNING');
        if (!badge) return;

        if (status === 'RUNNING') {
            badge.textContent = '실행 중';
            badge.className = 'admin-pill admin-pill-warn';
        } else if (status === 'PASSED') {
            badge.textContent = '통과';
            badge.className = 'admin-pill admin-pill-ok';
        } else if (status === 'FAILED' || status === 'ERROR') {
            badge.textContent = '실패';
            badge.className = 'admin-pill admin-pill-danger';
        } else {
            badge.textContent = '대기';
            badge.className = 'admin-pill admin-pill-muted';
        }
    }

    function applyIntegrationTestRun(run) {
        state.test.lastRun = run;

        const statusEl = document.getElementById('testStatStatus');
        if (statusEl) {
            if (run.status === 'PASSED') {
                statusEl.textContent = '전체 통과';
                statusEl.className = 'admin-kpi-val sys-status-ok';
            } else if (run.status === 'RUNNING') {
                statusEl.textContent = '실행 중';
                statusEl.className = 'admin-kpi-val test-status-running';
            } else {
                statusEl.textContent = run.status === 'ERROR' ? '오류' : '실패';
                statusEl.className = 'admin-kpi-val test-status-fail';
            }
        }

        const elapsedSec = ((Number(run.elapsedMs) || 0) / 1000).toFixed(2);
        setText('testStatusSub', `대상 존: ${run.zone || '-'} · ${elapsedSec}초`);

        const totalChecks = Number(run.totalChecks) || 0;
        const passedChecks = Number(run.passedChecks) || 0;
        const failedChecks = Number(run.failedChecks) || 0;
        setText('testResultRatio', `${passedChecks} / ${totalChecks}`);
        setText('testResultSub', `성공 ${passedChecks}건 · 실패 ${failedChecks}건`);

        // 진행 바 (CSP 준수: .admin-w-0 ~ .admin-w-100 클래스 사용)
        const progressWrap = document.getElementById('testProgressWrap');
        const progressFill = document.getElementById('testProgressFill');
        const pct = clampPercent(run.progressPercent);
        if (progressWrap) progressWrap.classList.remove('hidden');
        if (progressFill) progressFill.className = `test-progress-fill admin-w-${pct}`;
        setText('testProgressPct', `${pct}%`);
        if (run.status === 'RUNNING') {
            const curLabel = run.currentStep ? `${String(run.currentStep).padStart(2, '0')}번 시나리오 실행 중...` : '실행 준비 중...';
            setText('testProgressLabel', `${curLabel} (${run.completedStepCount ?? 0}/${run.totalStepCount ?? 0})`);
        } else {
            setText('testProgressLabel', `실행 종료 (${run.completedStepCount ?? 0}/${run.totalStepCount ?? 0} 단계 · ${elapsedSec}초)`);
        }

        // 모든 행 초기화 후 실행 결과 반영
        state.test.steps.forEach(s => setStepBadgeState(s.stepNumber, 'PENDING'));
        const stepResults = Array.isArray(run.stepResults) ? run.stepResults : [];
        stepResults.forEach(sr => setStepBadgeState(sr.stepNumber, sr.status));

        // 메타 문구
        const metaParts = [];
        if (run.startedAt) metaParts.push(`시작 ${run.startedAt}`);
        if (run.finishedAt) metaParts.push(`종료 ${run.finishedAt}`);
        metaParts.push(`소요 ${elapsedSec}초`);
        metaParts.push(run.auditRecorded ? '감사 로그 기록됨' : '감사 로그 대기/미기록');
        setText('testResultMeta', metaParts.join(' · '));

        // cleanup 경고 표시
        const warnBox = document.getElementById('testCleanupWarnBox');
        const warnings = Array.isArray(run.cleanupWarnings) ? run.cleanupWarnings : [];
        if (warnBox) {
            if (run.cleanupSucceeded === false || warnings.length > 0) {
                const frag = document.createDocumentFragment();
                frag.appendChild(createEl('div', 'test-cleanup-warn-title', '임시 데이터 자동 정리 경고'));
                if (warnings.length > 0) {
                    warnings.forEach(w => frag.appendChild(createEl('div', '', `• ${w}`)));
                } else {
                    frag.appendChild(createEl('div', '', '일부 임시 데이터 정리에 실패했습니다. 잔류 데이터 정리 버튼을 확인해 주세요.'));
                }
                warnBox.replaceChildren(frag);
                warnBox.classList.remove('hidden');
            } else {
                warnBox.replaceChildren();
                warnBox.classList.add('hidden');
            }
        }

        renderIntegrationTestLogs(run, stepResults);
    }

    function renderIntegrationTestLogs(run, stepResults) {
        const logBox = document.getElementById('testLogBox');
        const copyBtn = document.getElementById('testCopyLogBtn');
        if (!logBox) return;

        if (!stepResults || stepResults.length === 0) {
            logBox.replaceChildren(createEl('div', 'test-log-empty', '시나리오 실행 로그를 기다리는 중입니다...'));
            state.test.lastPlainLogs = '';
            if (copyBtn) copyBtn.disabled = true;
            return;
        }

        const frag = document.createDocumentFragment();
        const plainLines = [
            `[SubDNS 통합 테스트] runId=${run.runId || '-'} zone=${run.zone || '-'} status=${run.status || '-'}`
        ];

        stepResults.forEach(sr => {
            const group = createEl('div', 'test-log-group');
            const header = createEl('div', 'test-log-step-header');
            header.appendChild(createEl('span', '', sr.title || `${String(sr.stepNumber).padStart(2, '0')}. 시나리오`));

            const meta = createEl('span', 'test-log-step-meta');
            const srVariant = sr.status === 'PASSED' ? 'admin-pill-ok'
                : sr.status === 'RUNNING' ? 'admin-pill-warn'
                    : (sr.status === 'FAILED' || sr.status === 'ERROR') ? 'admin-pill-danger' : 'admin-pill-muted';
            const srText = sr.status === 'PASSED' ? '통과'
                : sr.status === 'RUNNING' ? '실행 중'
                    : (sr.status === 'FAILED' || sr.status === 'ERROR') ? '실패' : '대기';
            meta.append(
                createEl('span', '', `${sr.elapsedMs ?? 0}ms`),
                createPill(srText, srVariant)
            );
            header.appendChild(meta);
            group.appendChild(header);

            plainLines.push(`\n## ${sr.title || sr.stepNumber} [${sr.status}] (${sr.elapsedMs ?? 0}ms)`);

            const logs = Array.isArray(sr.logs) ? sr.logs : [];
            if (logs.length === 0) {
                const line = createEl('div', 'test-log-line');
                line.appendChild(createEl('span', 'admin-muted-text', sr.status === 'RUNNING' ? '진행 중...' : '기록된 상세 로그 없음'));
                group.appendChild(line);
            } else {
                logs.forEach(entry => {
                    const line = createEl('div', 'test-log-line');
                    const badge = createEl('span', entry.ok ? 'test-log-badge pass' : 'test-log-badge fail', entry.ok ? 'PASS' : 'FAIL');
                    const msg = createEl('span', '', entry.message || '');
                    line.append(badge, msg);
                    group.appendChild(line);
                    plainLines.push(`  [${entry.ok ? 'PASS' : 'FAIL'}] ${entry.message || ''}`);
                });
            }

            frag.appendChild(group);
        });

        const footer = createEl(
            'div',
            'test-log-footer',
            `총 ${run.totalChecks ?? 0}건 검증 · 성공 ${run.passedChecks ?? 0}건 · 실패 ${run.failedChecks ?? 0}건 · 소요 ${((Number(run.elapsedMs) || 0) / 1000).toFixed(2)}초`
        );
        frag.appendChild(footer);
        logBox.replaceChildren(frag);

        state.test.lastPlainLogs = plainLines.join('\n');
        if (copyBtn) copyBtn.disabled = false;
    }

    async function copyIntegrationTestLogs() {
        const text = state.test.lastPlainLogs;
        if (!text) return;
        try {
            if (navigator.clipboard && navigator.clipboard.writeText) {
                await navigator.clipboard.writeText(text);
            } else {
                const ta = document.createElement('textarea');
                ta.value = text;
                ta.setAttribute('readonly', '');
                ta.className = 'hidden';
                document.body.appendChild(ta);
                ta.select();
                document.execCommand('copy');
                document.body.removeChild(ta);
            }
            showToast('테스트 실행 로그를 클립보드에 복사했습니다.');
        } catch (e) {
            showToast('로그 복사에 실패했습니다.', true);
        }
    }

    function resetIntegrationTestView() {
        if (state.test.isRunning) {
            showToast('실행 중에는 초기화할 수 없습니다.', true);
            return;
        }
        clearTestPollTimer();
        state.test.runId = null;
        state.test.lastRun = null;
        state.test.lastPlainLogs = '';

        const statusEl = document.getElementById('testStatStatus');
        if (statusEl) {
            statusEl.textContent = '대기';
            statusEl.className = 'admin-kpi-val';
        }
        const selectedZone = document.getElementById('testZoneSelect')?.value || '-';
        setText('testStatusSub', `대상 존: ${selectedZone}`);
        setText('testResultRatio', '0 / 0');
        setText('testResultSub', '성공 0건 · 실패 0건');
        setText('testResultMeta', '아직 실행된 테스트가 없습니다. 상단에서 시나리오를 선택하고 실행해 주세요.');

        document.getElementById('testProgressWrap')?.classList.add('hidden');
        const fill = document.getElementById('testProgressFill');
        if (fill) fill.className = 'test-progress-fill admin-w-0';
        setText('testProgressPct', '0%');

        const warnBox = document.getElementById('testCleanupWarnBox');
        if (warnBox) {
            warnBox.replaceChildren();
            warnBox.classList.add('hidden');
        }

        const logBox = document.getElementById('testLogBox');
        if (logBox) {
            logBox.replaceChildren(createEl('div', 'test-log-empty', '실행 버튼을 누르면 시나리오별 검증 로그가 여기에 표시됩니다.'));
        }
        const copyBtn = document.getElementById('testCopyLogBtn');
        if (copyBtn) copyBtn.disabled = true;

        state.test.steps.forEach(s => setStepBadgeState(s.stepNumber, 'PENDING'));
    }

    function promptCleanupOrphanTestUsers() {
        const count = Number(state.test.meta?.orphanTestUserCount) || 0;
        openWriteConfirmModal({
            title: '잔류 임시 데이터 정리 확인',
            danger: true,
            summaryLines: [
                `감지된 잔류 계정(test_provider): ${count}건`,
                '해당 계정 및 소속 도메인·레코드를 모두 삭제합니다. (복구 불가)'
            ],
            confirmText: '잔류 데이터 정리',
            onConfirm: async () => {
                try {
                    const res = await apiFetch('/admin/integration-tests/cleanup-orphans', {
                        method: 'POST'
                    });
                    const found = Number(res?.foundUsers) || 0;
                    const deleted = Number(res?.deletedUsers) || 0;
                    const errs = Array.isArray(res?.errors) ? res.errors : [];
                    if (errs.length > 0) {
                        showToast(`잔류 계정 정리 부분 완료: ${deleted}/${found}건 삭제 (오류 ${errs.length}건)`, true);
                    } else {
                        showToast(`잔류 계정 정리 완료: ${deleted}/${found}건 삭제`);
                    }
                    loadStats();
                    loadAuditLogs();
                    await loadIntegrationTestMeta({ silentLoading: true });
                } catch (e) {}
            }
        });
    }

    return {
        showTab,
        searchUsers,
        searchDomains,
        loadZones,
        closeModal,
        checkSyncConsistency
    };
})();
