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
        zones: []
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
                const overlay = document.getElementById('adminModalOverlay');
                if (overlay && !overlay.classList.contains('hidden')) {
                    closeModal();
                }
            }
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
        if (++loadingCount === 1) showLoading(true);

        const rawCsrfToken = document.cookie.split('; ')
            .find(row => row.startsWith('XSRF-TOKEN='))
            ?.split('=')[1];
        const csrfToken = rawCsrfToken ? decodeURIComponent(rawCsrfToken) : null;

        const method = (options.method || 'GET').toUpperCase();
        const fetchOptions = { ...options };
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
            if (--loadingCount <= 0) {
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
        const tabIds = ['stats', 'users', 'domains', 'zones', 'sync'];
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

    return {
        showTab,
        searchUsers,
        searchDomains,
        loadZones,
        closeModal,
        checkSyncConsistency
    };
})();
