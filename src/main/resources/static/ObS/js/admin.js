const AdminApp = (() => {
document.addEventListener('DOMContentLoaded', () => {
    loadStats();
    searchUsers(); // Initial load
});

// --- UI Utilities ---
let loadingCount = 0;

function showLoading(show) {
    document.getElementById('loadingOverlay').classList.toggle('hidden', !show);
}

function openModal({ title, message, inputPlaceholder, onConfirm }) {
    const modal = document.getElementById('customModal');
    const input = document.getElementById('modalInput');
    document.getElementById('modalTitle').innerText = title || '확인';
    document.getElementById('modalMessage').innerText = message || '';
    
    if (inputPlaceholder) {
        input.classList.remove('hidden');
        input.placeholder = inputPlaceholder;
        input.value = '';
    } else {
        input.classList.add('hidden');
    }

    const confirmBtn = document.getElementById('modalConfirmBtn');
    const newConfirmBtn = confirmBtn.cloneNode(true);
    confirmBtn.parentNode.replaceChild(newConfirmBtn, confirmBtn);

    newConfirmBtn.onclick = () => {
        const val = input.value;
        closeModal();
        if (onConfirm) onConfirm(val);
    };

    modal.classList.remove('hidden');
}

function closeModal() {
    document.getElementById('customModal').classList.add('hidden');
}

async function apiFetch(url, options = {}) {
    if (++loadingCount === 1) showLoading(true);
    
    // CSRF 토큰 쿠키에서 읽어오기
    const rawCsrfToken = document.cookie.split('; ')
        .find(row => row.startsWith('XSRF-TOKEN='))
        ?.split('=')[1];
    const csrfToken = rawCsrfToken ? decodeURIComponent(rawCsrfToken) : null;

    if (csrfToken && (!options.method || options.method !== 'GET')) {
        options.headers = {
            ...options.headers,
            'X-XSRF-TOKEN': csrfToken
        };
    }

    try {
        const response = await fetch(url, options);
        if (!response.ok) {
            const err = await response.json().catch(() => ({}));
            throw new Error(err.message || '요청 처리에 실패했습니다.');
        }
        return response.headers.get('content-type')?.includes('application/json') ? await response.json() : null;
    } catch (e) {
        alert(e.message);
        throw e;
    } finally {
        if (--loadingCount <= 0) {
            loadingCount = 0;
            showLoading(false);
        }
    }
}

async function loadStats() {
    try {
        const data = await apiFetch('/admin/stats');
        document.getElementById('totalUsers').innerText = data.totalUsers;
        document.getElementById('bannedUsers').innerText = data.bannedUsers;
        document.getElementById('totalDomains').innerText = data.totalDomains;
        document.getElementById('totalZones').innerText = data.zones;
    } catch (e) {}
}

function showTab(tabName, btnEl) {
    document.querySelectorAll('.tab-content').forEach(tab => tab.classList.add('hidden'));
    document.querySelectorAll('.tab-btn').forEach(btn => btn.classList.remove('active'));
    
    document.getElementById(tabName + 'Tab').classList.remove('hidden');
    if (btnEl) btnEl.classList.add('active');

    if (tabName === 'zones') loadZones();
    if (tabName === 'domains') searchDomains();
}

function setStatusMessage(container, text) {
    const p = document.createElement('p');
    p.className = 'msg';
    p.textContent = text;
    container.replaceChildren(p);
}

// --- User Management ---
async function searchUsers() {
    const query = document.getElementById('userSearchInput').value;
    const list = document.getElementById('userList');
    setStatusMessage(list, '로딩 중...');

    try {
        const users = await apiFetch(`/admin/users?query=${encodeURIComponent(query)}`);
        if (users.length === 0) {
            setStatusMessage(list, '검색 결과가 없습니다.');
            return;
        }

        const fragment = document.createDocumentFragment();
        users.forEach(user => {
            const wrapper = document.createElement('div');
            wrapper.className = 'admin-item-wrapper';

            const item = document.createElement('div');
            item.className = 'admin-item';
            item.addEventListener('click', () => toggleUserDomains(user.id));

            const header = document.createElement('div');
            header.className = 'admin-item-header';

            const title = document.createElement('span');
            title.className = 'admin-item-title';
            title.textContent = `${user.provider}: ${user.providerId} (ID: ${user.id})`;

            const status = user.status || (user.banned ? 'BANNED' : 'ACTIVE');
            const badge = document.createElement('span');
            badge.className = `badge ${status === 'ACTIVE' ? 'badge-active' : 'badge-banned'}`;
            badge.textContent = status;

            header.appendChild(title);
            header.appendChild(badge);

            const actions = document.createElement('div');
            actions.className = 'admin-item-actions';
            actions.addEventListener('click', e => e.stopPropagation());

            if (status !== 'DELETE_PENDING') {
                const banBtn = document.createElement('button');
                banBtn.className = 'btn-admin';
                banBtn.textContent = user.banned ? '해제' : '정지';
                banBtn.addEventListener('click', () => toggleBan(user.id, !user.banned));
                actions.appendChild(banBtn);
            }

            const maxBtn = document.createElement('button');
            maxBtn.className = 'btn-admin';
            maxBtn.textContent = `한도(${user.maxDomains})`;
            maxBtn.addEventListener('click', () => changeMaxDomains(user.id, user.maxDomains));

            actions.appendChild(maxBtn);

            item.appendChild(header);
            item.appendChild(actions);

            const domainsContainer = document.createElement('div');
            domainsContainer.id = `userDomains-${user.id}`;
            domainsContainer.className = 'user-domains-container hidden';

            wrapper.appendChild(item);
            wrapper.appendChild(domainsContainer);
            fragment.appendChild(wrapper);
        });
        list.replaceChildren(fragment);
    } catch (e) {
        setStatusMessage(list, '데이터를 가져오는데 실패했습니다.');
    }
}

async function toggleUserDomains(userId) {
    const container = document.getElementById(`userDomains-${userId}`);
    if (!container.classList.contains('hidden')) {
        container.classList.add('hidden');
        return;
    }

    container.classList.remove('hidden');
    await loadUserDomains(userId);
}

// 사용자의 보유 도메인 목록을 컨테이너를 닫지 않고 재조회·렌더링
async function loadUserDomains(userId) {
    const container = document.getElementById(`userDomains-${userId}`);
    if (!container) return;

    setStatusMessage(container, '도메인 불러오는 중...');

    try {
        const domains = await apiFetch(`/admin/users/${encodeURIComponent(userId)}/domains`);
        if (domains.length === 0) {
            setStatusMessage(container, '보유한 도메인이 없습니다.');
            return;
        }

        const fragment = document.createDocumentFragment();
        const heading = document.createElement('h4');
        heading.className = 'admin-domain-list-title';
        heading.textContent = '보유 도메인 목록';
        fragment.appendChild(heading);

        domains.forEach(d => {
            const dItem = document.createElement('div');
            dItem.className = 'admin-sub-item';

            const header = document.createElement('div');
            header.className = 'admin-item-header';

            const title = document.createElement('span');
            title.className = 'admin-item-title admin-item-title-sm';
            title.textContent = `${d.fullDomain} (${d.recordType ?? '-'})`;
            header.appendChild(title);

            const content = document.createElement('div');
            content.className = 'word-break-all admin-item-content';
            content.textContent = d.content ?? '';

            const meta = document.createElement('div');
            meta.className = 'admin-item-meta';
            meta.textContent = `만료: ${d.expiryDate ?? '-'} | 상태: ${d.domainStatus ?? '-'}`;

            const actions = document.createElement('div');
            actions.className = 'admin-item-actions admin-item-actions-sm';

            const deleteBtn = document.createElement('button');
            deleteBtn.className = 'btn-admin btn-sm btn-cancel';
            deleteBtn.textContent = '삭제';
            deleteBtn.addEventListener('click', () => deleteDomain(d.id, d.fullDomain, () => {
                loadUserDomains(userId);
                loadStats();
            }));

            const expiryBtn = document.createElement('button');
            expiryBtn.className = 'btn-admin btn-sm';
            expiryBtn.textContent = '만료일';
            expiryBtn.addEventListener('click', () => changeExpiryDate(d.id, d.expiryDate ?? '-', () => loadUserDomains(userId)));

            actions.appendChild(deleteBtn);
            actions.appendChild(expiryBtn);

            dItem.appendChild(header);
            dItem.appendChild(content);
            dItem.appendChild(meta);
            dItem.appendChild(actions);
            fragment.appendChild(dItem);
        });
        container.replaceChildren(fragment);
    } catch (e) {
        setStatusMessage(container, '데이터 로드 실패');
    }
}

async function toggleBan(userId, banned) {
    openModal({
        title: banned ? '계정 정지' : '계정 해제',
        message: banned ? '해당 사용자를 정지하시겠습니까?' : '해당 사용자의 정지를 해제하시겠습니까?',
        onConfirm: async () => {
            try {
                await apiFetch(`/admin/users/${userId}/ban?banned=${banned}`, { method: 'POST' });
                searchUsers();
                loadStats();
            } catch (e) {}
        }
    });
}

async function changeMaxDomains(userId, current) {
    openModal({
        title: '한도 수정',
        message: '새로운 최대 도메인 한도를 입력하세요.',
        inputPlaceholder: current.toString(),
        onConfirm: async (newVal) => {
            const trimmed = newVal ? String(newVal).trim() : '';
            if (!/^\d+$/.test(trimmed)) {
                alert('0 이상의 정수를 입력하세요.');
                return;
            }
            try {
                await apiFetch(`/admin/users/${encodeURIComponent(userId)}/maxDomains?maxDomains=${encodeURIComponent(trimmed)}`, { method: 'POST' });
                searchUsers();
            } catch (e) {}
        }
    });
}

// --- Domain Management ---
let currentDomainPage = 0;

async function searchDomains(page = 0) {
    currentDomainPage = page;
    const query = document.getElementById('domainSearchInput').value;
    const sortSelect = document.getElementById('domainSortSelect');
    const sortVal = sortSelect ? sortSelect.value.split(',') : ['expiryDate', 'asc'];
    const list = document.getElementById('domainList');
    const pagination = document.getElementById('domainPagination');

    setStatusMessage(list, '로딩 중...');
    if (pagination) pagination.replaceChildren();

    try {
        const url = `/admin/domains?query=${encodeURIComponent(query)}&page=${page}&size=10&sort=${encodeURIComponent(sortVal[0] + ',' + sortVal[1])}`;
        const data = await apiFetch(url);

        if (data.content.length === 0) {
            setStatusMessage(list, '검색 결과가 없습니다.');
            return;
        }

        const fragment = document.createDocumentFragment();
        data.content.forEach(d => {
            const item = document.createElement('div');
            item.className = 'admin-item';

            const header = document.createElement('div');
            header.className = 'admin-item-header';

            const title = document.createElement('span');
            title.className = 'admin-item-title';
            title.textContent = `${d.fullDomain} (${d.recordType ?? '-'})`;

            const status = d.domainStatus ?? '-';
            const badge = document.createElement('span');
            badge.className = `badge ${status === 'ACTIVE' ? 'badge-active' : 'badge-banned'}`;
            badge.textContent = status;

            header.appendChild(title);
            header.appendChild(badge);

            const content = document.createElement('div');
            content.className = 'word-break-all admin-item-content-list';
            content.textContent = d.content ?? '';

            const meta = document.createElement('div');
            meta.className = 'admin-item-meta-list';
            meta.textContent = `소유자 ID: ${d.userId ?? '-'} (${d.providerId ?? '-'}) | 만료: ${d.expiryDate ?? '-'}`;

            const actions = document.createElement('div');
            actions.className = 'admin-item-actions';

            const deleteBtn = document.createElement('button');
            deleteBtn.className = 'btn-admin btn-cancel';
            deleteBtn.textContent = '강제삭제';
            deleteBtn.addEventListener('click', () => deleteDomain(d.id, d.fullDomain, () => {
                searchDomains(currentDomainPage);
                loadStats();
            }));

            const transferBtn = document.createElement('button');
            transferBtn.className = 'btn-admin';
            transferBtn.textContent = '소유권이전';
            transferBtn.addEventListener('click', () => transferDomain(d.id, d.fullDomain, () => searchDomains(currentDomainPage)));

            const expiryBtn = document.createElement('button');
            expiryBtn.className = 'btn-admin';
            expiryBtn.textContent = '만료일';
            expiryBtn.addEventListener('click', () => changeExpiryDate(d.id, d.expiryDate ?? '-', () => searchDomains(currentDomainPage)));

            actions.appendChild(deleteBtn);
            actions.appendChild(transferBtn);
            actions.appendChild(expiryBtn);

            item.appendChild(header);
            item.appendChild(content);
            item.appendChild(meta);
            item.appendChild(actions);
            fragment.appendChild(item);
        });
        list.replaceChildren(fragment);

        if (pagination) renderPagination(data, pagination, searchDomains);
    } catch (e) {
        setStatusMessage(list, '데이터를 가져오는데 실패했습니다.');
    }
}

function renderPagination(pageData, container, callback) {
    if (pageData.totalPages <= 1) return;

    const nav = document.createElement('div');
    nav.className = 'paging-nav';

    if (!pageData.first) {
        const prev = document.createElement('button');
        prev.innerText = '이전';
        prev.onclick = () => callback(pageData.number - 1);
        nav.appendChild(prev);
    }

    const info = document.createElement('span');
    info.innerText = `${pageData.number + 1} / ${pageData.totalPages}`;
    nav.appendChild(info);

    if (!pageData.last) {
        const next = document.createElement('button');
        next.innerText = '다음';
        next.onclick = () => callback(pageData.number + 1);
        nav.appendChild(next);
    }

    container.appendChild(nav);
}

async function changeExpiryDate(domainId, current, onDone) {
    openModal({
        title: '만료일 수정',
        message: `현재 만료일: ${current}. 새로운 만료일을 입력하세요 (YYYY-MM-DD).`,
        inputPlaceholder: 'YYYY-MM-DD',
        onConfirm: async (newDate) => {
            if (!/^\d{4}-\d{2}-\d{2}$/.test(newDate)) {
                alert('날짜 형식이 올바르지 않습니다 (YYYY-MM-DD).');
                return;
            }
            try {
                await apiFetch(`/admin/domains/${domainId}/expiry?expiryDate=${newDate}`, { method: 'POST' });
                if (onDone) onDone();
                else {
                    searchDomains(currentDomainPage);
                    searchUsers();
                }
            } catch (e) {}
        }
    });
}

async function deleteDomain(domainId, fullDomain, onDone) {
    openModal({
        title: '도메인 삭제',
        message: `'${fullDomain}' 도메인을 즉시 삭제하시겠습니까?`,
        onConfirm: async () => {
            try {
                await apiFetch(`/admin/domains/${encodeURIComponent(domainId)}`, { method: 'DELETE' });
                if (onDone) onDone();
                else searchDomains(currentDomainPage);
            } catch (e) {}
        }
    });
}

async function transferDomain(domainId, fullDomain, onDone) {
    openModal({
        title: '소유권 이전',
        message: `'${fullDomain}' 도메인을 이전할 새로운 User ID를 입력하세요.`,
        inputPlaceholder: 'User ID',
        onConfirm: async (newId) => {
            const trimmedId = newId ? String(newId).trim() : '';
            if (!/^\d+$/.test(trimmedId)) {
                alert('올바른 숫자 User ID를 입력하세요.');
                return;
            }
            try {
                await apiFetch(`/admin/domains/${encodeURIComponent(domainId)}/transfer?newUserId=${encodeURIComponent(trimmedId)}`, { method: 'POST' });
                if (onDone) onDone();
                else searchDomains(currentDomainPage);
            } catch (e) {}
        }
    });
}

// --- Zone Management ---
async function loadZones() {
    const list = document.getElementById('zoneList');
    setStatusMessage(list, '로딩 중...');
    try {
        const zones = await apiFetch('/admin/zones');
        const fragment = document.createDocumentFragment();
        zones.forEach(z => {
            const item = document.createElement('div');
            item.className = 'admin-item';

            const header = document.createElement('div');
            header.className = 'admin-item-header';

            const title = document.createElement('span');
            title.className = 'admin-item-title';
            title.textContent = z.name;
            header.appendChild(title);

            const actions = document.createElement('div');
            actions.className = 'admin-item-actions';

            const deleteBtn = document.createElement('button');
            deleteBtn.className = 'btn-admin btn-cancel';
            deleteBtn.textContent = '존 삭제';
            deleteBtn.addEventListener('click', () => deleteZone(z.name));
            actions.appendChild(deleteBtn);

            item.appendChild(header);
            item.appendChild(actions);
            fragment.appendChild(item);
        });
        list.replaceChildren(fragment);
    } catch (e) {
        setStatusMessage(list, '데이터를 가져오는데 실패했습니다.');
    }
}

async function addZone() {
    const zone = document.getElementById('zoneAddInput').value;
    if (!zone) return;
    try {
        await apiFetch(`/admin/zones?zone=${encodeURIComponent(zone)}`, { method: 'POST' });
        document.getElementById('zoneAddInput').value = '';
        loadZones();
        loadStats();
    } catch (e) {}
}

async function deleteZone(zone) {
    openModal({
        title: '존 삭제',
        message: `'${zone}' 존을 삭제하면 소속된 모든 서브도메인이 삭제됩니다. 확인을 위해 'DELETE'를 입력하세요.`,
        inputPlaceholder: 'DELETE',
        onConfirm: async (code) => {
            if (code !== 'DELETE') return;
            try {
                await apiFetch(`/admin/deleteZone/${encodeURIComponent(zone)}/${encodeURIComponent(code)}`, { method: 'POST' });
                loadZones();
                loadStats();
            } catch (e) {}
        }
    });
}

return {
    showTab,
    searchUsers,
    searchDomains,
    addZone,
    closeModal
};
})();
