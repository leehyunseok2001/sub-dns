let recordMap = {};
let selectedDomain = '';
let selectedZone = '';

function getCsrfToken() {
  const match = document.cookie.match(new RegExp('(^| )XSRF-TOKEN=([^;]+)'));
  return match ? decodeURIComponent(match[2]) : '';
}

const originalFetch = window.fetch;
window.fetch = async function(resource, config) {
  if (config && ['POST', 'PUT', 'DELETE', 'PATCH'].includes(config.method ? config.method.toUpperCase() : '')) {
    config.headers = config.headers || {};
    config.headers['X-XSRF-TOKEN'] = getCsrfToken();
  }
  return originalFetch(resource, config);
};

function createMessageParagraph(text) {
  const p = document.createElement('p');
  p.textContent = text;
  return p;
}

// 도메인 검색
async function searchDomain() {
  const subDomainInput = document.getElementById('searchInput');
  if (!subDomainInput) return;

  const subDomain = subDomainInput.value.trim();
  const resultDiv = document.getElementById('searchResult');

  if (!subDomain) {
    resultDiv.replaceChildren(createMessageParagraph('검색할 도메인 이름을 입력해주세요.'));
    return;
  }

  try {
    const response = await fetch(`/api/available-domains/${encodeURIComponent(subDomain)}`);
    const result = await response.json();

    if (!response.ok) {
      throw new Error(result.message);
    }

    let auth = false;
    const authResponse = await fetch('/api/me');
    if (authResponse.ok) {
      auth = true;
    }

    const fragment = document.createDocumentFragment();
    for (const zone of result.zones) {
      const fullDomain = `${subDomain}.${zone.name}`;
      const itemDiv = document.createElement('div');

      if (zone.canAdd) {
        itemDiv.className = 'item status-ok';
        if (auth) {
          itemDiv.textContent = `${fullDomain} 사용 가능 합니다. [클릭하여 등록 가능]`;
          itemDiv.addEventListener('click', () => {
            location.href = `/domains/detail?subDomain=${encodeURIComponent(subDomain)}&zone=${encodeURIComponent(zone.name)}`;
          });
        } else {
          itemDiv.textContent = `${fullDomain} 사용 가능 합니다. [로그인 후 등록 가능]`;
          itemDiv.addEventListener('click', () => {
            location.href = '/login';
          });
        }
      } else {
        itemDiv.className = 'item status-no';
        itemDiv.textContent = `${fullDomain} 는 이미 등록되었거나 제한된 도메인 입니다.`;
      }

      fragment.appendChild(itemDiv);
    }

    resultDiv.replaceChildren(fragment);

  } catch (error) {
    resultDiv.replaceChildren(createMessageParagraph('도메인 검색 중 오류 발생'));
  }
}

async function openDomainDetail(subDomain, zone, isNew) {
  const normalizedSubDomain = subDomain ? String(subDomain).trim() : '';
  const normalizedZone = zone ? String(zone).trim() : '';
  selectedDomain = normalizedSubDomain;
  selectedZone = normalizedZone;

  if (!normalizedSubDomain || !normalizedZone) {
    alert("유효하지 않은 도메인 정보입니다.");
    location.href = '/domains';
    return;
  }

  bindRecordCheckboxes();

  if (isNew) {
    recordMap = {};
    const aCheckbox = document.querySelector('[data-record-type="A"]');
    if (aCheckbox) aCheckbox.checked = true;
    syncRecordFormUI('A');
    return;
  }

  try {
    const response = await fetch(
      `/api/get-records/${encodeURIComponent(normalizedSubDomain)}/${encodeURIComponent(normalizedZone)}`
    );
    if (response.status === 400) {
      alert("유효하지 않은 도메인 정보입니다.");
      location.href = '/domains';
      return;
    }

    if (response.status === 401) {
      alert("로그인이 필요합니다.");
      location.href = '/login';
      return;
    }

    if (response.status === 403) {
      alert("해당 도메인에 대한 접근 권한이 없습니다.");
      location.href = '/domains';
      return;
    }

    if (!response.ok) {
      recordMap = {};
      syncRecordFormUI();
      return;
    }

    const recordList = await response.json();

    recordMap = {};
    for (const record of recordList) {
      recordMap[record.type] = {
        content: record.content,
        ttl: record.ttl,
        status: record.status
      };
    }

    populateRecordForm();
    syncRecordFormUI();
  } catch (err) {
    alert("도메인 정보를 불러오는 중 오류가 발생했습니다.");
    location.href = '/domains';
  }
}

// 체크박스 변경 이벤트 바인딩 (중복 방지)
function bindRecordCheckboxes() {
  document.querySelectorAll('[data-record-type]').forEach(cb => {
    if (cb.dataset.bound) return;
    cb.dataset.bound = 'true';
    cb.addEventListener('change', () => syncRecordFormUI(cb.dataset.recordType));
  });
}

// 조회된 기존 레코드들을 체크박스·입력칸·상태 배지에 반영
function populateRecordForm() {
  document.querySelectorAll('[data-record-type]').forEach(cb => {
    const type = cb.dataset.recordType;
    const input = document.querySelector(`[data-record-input="${type}"]`);
    const statusBadge = document.querySelector(`[data-record-status="${type}"]`);
    const info = recordMap[type];

    if (info) {
      cb.checked = true;
      if (input) input.value = info.content ?? '';
      if (statusBadge) {
        const status = info.status || 'ACTIVE';
        statusBadge.classList.remove('hidden', 'record-status-active', 'record-status-pending');
        statusBadge.classList.add(status === 'ACTIVE' ? 'record-status-active' : 'record-status-pending');
        statusBadge.textContent = status === 'ACTIVE' ? 'ACTIVE' : `${status} (동기화 중)`;
      }
    } else {
      cb.checked = false;
      if (input) input.value = '';
      if (statusBadge) {
        statusBadge.classList.add('hidden');
        statusBadge.textContent = '';
      }
    }
  });
}

// CNAME <-> A/AAAA/TXT 상호 배타 및 입력칸 활성 상태 동기화
function syncRecordFormUI(changedType) {
  const checkboxes = Array.from(document.querySelectorAll('[data-record-type]'));
  const cnameBox = document.querySelector('[data-record-type="CNAME"]');
  if (!cnameBox) return;

  const nonCnameBoxes = checkboxes.filter(cb => cb.dataset.recordType !== 'CNAME');

  if (changedType === 'CNAME' && cnameBox.checked) {
    nonCnameBoxes.forEach(cb => { cb.checked = false; });
  } else if (changedType && changedType !== 'CNAME') {
    const target = document.querySelector(`[data-record-type="${changedType}"]`);
    if (target && target.checked) {
      cnameBox.checked = false;
    }
  }

  const anyNonCnameChecked = nonCnameBoxes.some(cb => cb.checked);
  const anyChecked = cnameBox.checked || anyNonCnameChecked;

  checkboxes.forEach(cb => {
    const type = cb.dataset.recordType;
    const card = document.querySelector(`[data-record-card="${type}"]`);
    const input = document.querySelector(`[data-record-input="${type}"]`);
    const isCname = type === 'CNAME';

    if (input) input.disabled = !cb.checked;
    if (card) {
      card.classList.toggle('checked', cb.checked);
      card.classList.toggle('muted', !cb.checked && ((isCname && anyNonCnameChecked) || (!isCname && cnameBox.checked)));
    }
  });

  const saveBtn = document.getElementById('saveBtn');
  if (saveBtn) saveBtn.disabled = !anyChecked;
}

async function logout() {
  try {
    const result = await fetch('/logout', {
      method: 'POST',
      credentials: 'include'
    });

    if (!result.ok) {
      throw new Error();
    }

    window.location.href = '/';
  } catch (e) {
    alert('로그아웃 처리 중 오류가 발생했습니다.');
  }
}

function loginWithGitHub() {
  const agreeCheckbox = document.getElementById('agree');

  if (agreeCheckbox && !agreeCheckbox.checked) {
    alert("이용약관에 동의해야 로그인이 가능합니다.");
    return;
  }

  window.location.href = "/oauth2/authorization/github";
}

function loginWithGoogle() {
  const agreeCheckbox = document.getElementById('agree');

  if (agreeCheckbox && !agreeCheckbox.checked) {
    alert("이용약관에 동의해야 로그인이 가능합니다.");
    return;
  }

  window.location.href = "/oauth2/authorization/google";
}

// 도메인 불러오기
async function loadUserDomains() {
  const listDiv = document.getElementById('domainList');
  if (!listDiv) return;

  try {
    const response = await fetch('/api/my-domains');

    const statusCode = response.status;
    if (statusCode === 401) {
      const p = document.createElement('p');
      p.append('로그인이 필요합니다. ');
      const loginLink = document.createElement('a');
      loginLink.href = '/login';
      loginLink.textContent = '로그인 페이지로 이동';
      p.appendChild(loginLink);
      listDiv.replaceChildren(p);
      return;
    }
    if (statusCode === 404) {
      listDiv.replaceChildren(createMessageParagraph('보유한 도메인이 없습니다.'));
      return;
    }
    if (!response.ok) {
      listDiv.replaceChildren(createMessageParagraph('서버 오류가 발생했습니다. 나중에 다시 시도해주세요.'));
      return;
    }

    const domains = await response.json();

    if (domains.length > 0) {
      const fragment = document.createDocumentFragment();
      for (const haveDomain of domains) {
        const domainDiv = document.createElement('div');
        domainDiv.className = 'item';
        const statusSuffix = haveDomain.status && haveDomain.status !== 'ACTIVE'
          ? ` [${haveDomain.status}]`
          : '';
        domainDiv.textContent = `${haveDomain.subDomain}.${haveDomain.zone}${statusSuffix}`;
        domainDiv.addEventListener('click', () => {
          location.href = `/domains/detail?subDomain=${encodeURIComponent(haveDomain.subDomain)}&zone=${encodeURIComponent(haveDomain.zone)}`;
        });

        const expiryDiv = document.createElement('div');
        const expClass = getExpirationClass(haveDomain.expirationDate);
        expiryDiv.className = expClass ? `${expClass} status-clickable` : 'status-clickable';
        expiryDiv.textContent = haveDomain.expirationDate
          ? `만료일: ${new Date(haveDomain.expirationDate).toLocaleDateString()}`
          : '만료일 정보 없음';
        expiryDiv.addEventListener('click', () => {
          renewDate(haveDomain.subDomain, haveDomain.zone);
        });

        fragment.appendChild(domainDiv);
        fragment.appendChild(expiryDiv);
      }
      listDiv.replaceChildren(fragment);
    } else {
      listDiv.replaceChildren(createMessageParagraph('보유한 도메인이 없습니다. 도메인을 검색하여 추가해보세요.'));
    }
  } catch (error) {
    listDiv.replaceChildren(createMessageParagraph('도메인 목록을 불러오는 중 오류가 발생했습니다.'));
  }
}

// 도메인 등록/수정 일괄 제출
async function submitRegistration() {
  if (!selectedZone || !selectedDomain) {
    alert('유효하지 않은 도메인 정보입니다.');
    return;
  }

  const checkedBoxes = Array.from(document.querySelectorAll('[data-record-type]:checked'));
  if (checkedBoxes.length === 0) {
    alert('최소 1개 이상의 레코드를 선택해주세요.');
    return;
  }

  const records = [];
  for (const cb of checkedBoxes) {
    const type = cb.dataset.recordType;
    const input = document.querySelector(`[data-record-input="${type}"]`);
    const content = input ? input.value.trim() : '';
    if (!content) {
      alert(`${type} 레코드의 값을 입력해주세요.`);
      if (input) input.focus();
      return;
    }
    records.push({ type, content });
  }

  try {
    const response = await fetch('/api/records', {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ subDomain: selectedDomain, zone: selectedZone, records }),
    });

    const statusCode = response.status;
    switch (statusCode) {
      case 200:
        alert('도메인 정보가 성공적으로 업데이트되었습니다.');
        location.href = '/domains';
        break;
      case 400:
        alert('옳바르지 않은 내용을 입력하였습니다.');
        break;
      case 401:
        alert("로그인이 필요합니다.");
        location.href = '/login';
        break;
      case 403:
        alert("해당 도메인에 대한 접근 권한이 없습니다.");
        location.href = '/domains';
        break;
      case 409:
        alert("최대 도메인 수 초과 혹은 이미 작업중인 도메인 입니다.");
        location.href = '/domains';
        break;
      default:
        alert('도메인 정보 업데이트가 실패하였습니다.');
        break;
    }
  } catch (error) {
    alert('도메인 등록/수정 과정 중 서버 통신과 오류가 발생했습니다.');
  }
}

// 도메인 삭제
async function deleteDomain() {
  if (!selectedZone || !selectedDomain) {
    alert('도메인이 선택되지 않은 오류가 발생했습니다. 도메인 선택부터 다시 진행해주세요.');
    return;
  }

  const result = confirm(`${selectedDomain}.${selectedZone} 도메인을 정말 삭제하시겠습니까? 이 작업은 되돌릴 수 없습니다. (선택시 바로 삭제됩니다)`);

  if (!result) {
    return;
  }

  try {
    const response = await fetch(`/api/delete-record/${encodeURIComponent(selectedDomain)}/${encodeURIComponent(selectedZone)}`, {
      method: 'DELETE',
    });
    const statusCode = response.status;

    if (statusCode === 401) {
      alert("로그인이 필요합니다.");
      location.href = '/login';
      return;
    }

    if (statusCode === 403) {
      alert("해당 도메인에 대한 접근 권한이 없습니다.");
      location.href = '/domains';
      return;
    }

    if (response.ok) {
      alert('도메인이 성공적으로 삭제되었습니다.');
      location.href = '/domains';
    } else {
      alert('알 수 없는 오류가 발생했습니다.');
    }

  } catch (error) {
    alert('도메인 삭제 과정 중 서버 통신과 오류가 발생했습니다.');
  }
}

// 회원탈퇴
async function leave() {
  const pass = prompt("정말로 회원탈퇴를 진행하시겠습니까? 탈퇴를 원하시면 '탈퇴' 를 입력해주세요.");
  if (pass !== "탈퇴") {
    alert("회원탈퇴가 취소되었습니다.");
    return;
  }

  try {
    const response = await fetch('/api/leave', {
      method: 'DELETE',
    });

    if (response.ok) {
      alert('회원탈퇴가 성공적으로 처리되었습니다. 모든 데이터는 즉각 삭제 됩니다.');
      window.location.href = '/';
    } else {
      alert('회원탈퇴 중 오류가 발생했습니다. 다시 시도해주세요.');
    }
  } catch (error) {
      alert('서버와의 통신 중 오류가 발생했습니다. 다시 시도해주세요.');
  }
}

// 만료일 갱신
async function renewDate(subDomain, zone) {
  try {
    const response = await fetch(`/api/update-record/${encodeURIComponent(subDomain)}/${encodeURIComponent(zone)}`, {
      method: 'PATCH',
    });

    const resultCode = response.status;

    if (resultCode === 200) {
      alert('도메인 만료일이 성공적으로 갱신되었습니다.');
      location.reload();
    } else if (resultCode === 401) {
      alert('로그인이 필요합니다.');
      location.href = '/login';
    } else if (resultCode === 403) {
      alert('해당 도메인에 대한 접근 권한이 없습니다.');
    } else if (resultCode === 400) {
      alert('만료일 갱신은 1달 전 부터 가능합니다.');
    } else {
      alert('도메인 만료일 갱신 중 오류가 발생했습니다. 다시 시도해주세요.');
    }
  } catch (error) {
    alert('서버와의 통신 중 오류가 발생했습니다.');
  }
}

// 만료일에 맞는 id 반환
function getExpirationClass(expirationDate) {
  if (!expirationDate) return '';

  const now = new Date();
  const expire = new Date(expirationDate);

  const diffMs = expire - now;
  const diffDays = diffMs / (1000 * 60 * 60 * 24);

  return diffDays < 30 ? 'status-no' : '';
}

// User Menu Dropdown Toggle
function toggleMenu(e, el) {
  const dropdown = el.nextElementSibling;
  document.querySelectorAll('.user-dropdown').forEach(d => {
    if (d !== dropdown) d.classList.remove('show');
  });
  dropdown.classList.toggle('show');
  if (e) {
    e.stopPropagation();
  }
}

// 바깥 클릭 시 닫기
document.addEventListener('click', () => {
  document.querySelectorAll('.user-dropdown').forEach(d => d.classList.remove('show'));
});

function openMobileLeavePopup() {
  document.getElementById('mobileLeavePopup')?.classList.remove('hidden');
  document.getElementById('headerNav')?.classList.remove('active');
}

function closeMobileLeavePopup() {
  document.getElementById('mobileLeavePopup')?.classList.add('hidden');
}

// CSP 준수를 위해 공통 헤더·페이지별 이벤트와 초기화를 외부 JS에서 일괄 바인딩
document.addEventListener('DOMContentLoaded', () => {
  document.querySelectorAll('[data-href]').forEach(el => {
    el.addEventListener('click', () => {
      const target = el.dataset.href;
      if (target) location.href = target;
    });
  });

  document.getElementById('mobileMenuBtn')?.addEventListener('click', () => {
    document.getElementById('headerNav')?.classList.toggle('active');
  });

  document.querySelectorAll('[data-action="open-mobile-leave"]').forEach(el => {
    el.addEventListener('click', openMobileLeavePopup);
  });
  document.querySelectorAll('[data-action="close-mobile-leave"]').forEach(el => {
    el.addEventListener('click', closeMobileLeavePopup);
  });
  document.querySelectorAll('[data-action="confirm-mobile-leave"]').forEach(el => {
    el.addEventListener('click', () => {
      closeMobileLeavePopup();
      leave();
    });
  });
  document.querySelectorAll('[data-action="toggle-user-menu"]').forEach(el => {
    el.addEventListener('click', e => toggleMenu(e, el));
  });
  document.querySelectorAll('[data-action="logout"]').forEach(el => {
    el.addEventListener('click', e => {
      e.preventDefault();
      logout();
    });
  });
  document.querySelectorAll('[data-action="leave"]').forEach(el => {
    el.addEventListener('click', e => {
      e.preventDefault();
      leave();
    });
  });

  document.getElementById('searchBtn')?.addEventListener('click', searchDomain);
  document.getElementById('searchInput')?.addEventListener('keydown', e => {
    if (e.key === 'Enter') searchDomain();
  });

  document.getElementById('githubLoginBtn')?.addEventListener('click', loginWithGitHub);
  document.getElementById('googleLoginBtn')?.addEventListener('click', loginWithGoogle);

  document.getElementById('saveBtn')?.addEventListener('click', submitRegistration);
  document.getElementById('deleteDomainBtn')?.addEventListener('click', deleteDomain);

  const mainEl = document.getElementById('content');
  if (mainEl?.dataset.page === 'domain-list') {
    loadUserDomains();
  } else if (mainEl?.dataset.page === 'domain-detail') {
    const subDomainParam = mainEl.dataset.subDomain;
    const zoneParam = mainEl.dataset.zone;
    const isNewParam = mainEl.dataset.isNew === 'true';
    if (subDomainParam && zoneParam) {
      openDomainDetail(subDomainParam, zoneParam, isNewParam);
    }
  }

  const signupForm = document.getElementById('signupForm');
  const agreeCheckbox = document.getElementById('agree');
  const signupBtn = document.getElementById('signupBtn');
  if (signupForm && agreeCheckbox && signupBtn) {
    agreeCheckbox.addEventListener('change', () => {
      signupBtn.disabled = !agreeCheckbox.checked;
    });
    signupForm.addEventListener('submit', () => {
      signupBtn.disabled = true;
      signupBtn.textContent = '처리 중...';
    });
  }
});
