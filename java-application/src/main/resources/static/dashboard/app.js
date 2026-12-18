'use strict';
const $ = id => document.getElementById(id);
const value = x => x === null || x === undefined ? '—' : String(x);
const number = x => typeof x === 'number' && Number.isFinite(x) ? x.toLocaleString() : '—';
const date = x => x && !Number.isNaN(Date.parse(x)) ? new Date(x).toLocaleString() : value(x);
const set = (id, x) => { $(id).textContent = value(x); };
async function api(path) {
  const response = await fetch('/api/v1/' + path, {cache:'no-store',signal:AbortSignal.timeout(4000)});
  if (!response.ok) throw new Error('HTTP ' + response.status);
  return response.json();
}
function table(id, data, cols, empty) {
  const body = $(id); body.replaceChildren();
  if (!Array.isArray(data) || !data.length) {
    const tr = body.insertRow(); const td = tr.insertCell(); td.colSpan = cols.length;
    td.textContent = empty; return;
  }
  for (const item of data) {
    const tr = body.insertRow();
    for (const col of cols) {
      const td = tr.insertCell(); td.textContent = value(col(item));
      if (id === 'alerts' && td.cellIndex === 1) {
        const severity = String(item.severity).toLowerCase();
        if (['critical','high','medium','low'].includes(severity)) td.classList.add(severity);
      }
    }
  }
}
function details(id, pairs) {
  const el = $(id); el.replaceChildren();
  for (const [name,val] of pairs) {
    const row = document.createElement('div');
    const label = document.createElement('span'); label.textContent = name;
    const n = document.createElement('strong'); n.textContent = number(val);
    row.append(label,n); el.append(row);
  }
}
function chart(events) {
  const el = $('chart'); el.replaceChildren();
  if (!Array.isArray(events)) { el.textContent = 'File activity unavailable'; return; }
  const types = [['Created','FILE_CREATED'],['Modified','FILE_MODIFIED'],['Deleted','FILE_DELETED'],['Renamed','FILE_RENAMED']];
  const counts = types.map(([,type]) => events.filter(e => e.eventType === type).length);
  const max = Math.max(1,...counts);
  types.forEach(([label],i) => {
    const row = document.createElement('div'); row.className = 'bar';
    const name = document.createElement('span'); name.textContent = label;
    const track = document.createElement('div'); track.className = 'track';
    const fill = document.createElement('div'); fill.className = 'fill'; fill.style.width = `${100*counts[i]/max}%`;
    const count = document.createElement('span'); count.textContent = counts[i];
    track.append(fill); row.append(name,track,count); el.append(row);
  });
}
function analysisRow(resultResponse) {
  const result = resultResponse?.result ?? {};
  const output = result.output ?? {};
  const execution = output.execution ?? {};
  const risk = output.risk ?? null;
  const backend = execution.backend || (Number.isFinite(output.mpiProcesses) ? `MPI · ${output.mpiProcesses} ranks` : '—');
  let riskSignal = 'No risk score returned';
  if (resultResponse?.synthetic || result.synthetic) {
    riskSignal = 'Synthetic · detection not performed';
  } else if (risk && Number.isFinite(risk.score) && risk.severity) {
    riskSignal = `${risk.score.toFixed(2)} · ${risk.severity}`;
  }
  return {
    taskId: resultResponse?.taskId,
    mode: `${value(result.analysisMode)} / ${value(result.engine)}`,
    backend,
    riskSignal,
    collectedAt: date(resultResponse?.collectedAt)
  };
}
let busy = false;
let refreshQueued = false;
async function refresh() {
  if (busy) { refreshQueued = true; return; }
  busy = true; $('refresh').disabled = true;
  try {
    const paths = ['health','endpoints?limit=100','alerts?limit=100','events?limit=100','statistics','analysis-results?limit=5'];
    const results = await Promise.allSettled(paths.map(api));
    const [health,endpoints,alerts,events,stats,storedResults] = results.map(r => r.status === 'fulfilled' ? r.value : null);
    const resultItems = Array.isArray(storedResults?.items) ? storedResults.items : [];
    const successfulAnalysisResults = resultItems.map(analysisRow);
    set('health',health ? 'Server: ' + value(health.status) : 'Health unavailable');
    set('endpoint-total',number(endpoints?.pagination?.total));
    set('event-total',number(stats?.totalEvents ?? events?.pagination?.total));
    set('alert-total',number(alerts?.pagination?.total));
    set('average',stats && stats.completedTasks > 0 ? number(stats.averageTaskProcessingMillis) + ' ms' : '—');
    details('workers',[['Total',stats?.totalWorkers],['Online',stats?.onlineWorkers],['Busy',stats?.busyWorkers],['Offline',stats?.offlineWorkers],['Error',stats?.errorWorkers]]);
    details('tasks',[['Pending',stats?.pendingTasks],['Assigned',stats?.assignedTasks],['Running',stats?.runningTasks],['Completed',stats?.completedTasks],['Failed',stats?.failedTasks],['Batches',stats?.processedBatches]]);
    table('endpoints',endpoints?.items,[e=>e.agentId,e=>e.status,e=>date(e.firstSeenUtc),e=>date(e.lastSeenUtc)],endpoints?'No endpoints recorded':'Endpoint API unavailable');
    table('alerts',alerts?.items,[e=>e.agentId,e=>e.severity,e=>e.riskScore,e=>e.summary,e=>date(e.createdAtUtc)],alerts?'No stored alerts':'Alert API unavailable');
    table('analysis-results',successfulAnalysisResults,[r=>r.taskId,r=>r.mode,r=>r.backend,r=>r.riskSignal,r=>r.collectedAt],storedResults?'No completed analysis results':'Analysis results unavailable');
    table('events',events?.items,[e=>e.agentId,e=>e.eventType,e=>e.filePath,e=>date(e.occurredAtUtc)],events?'No stored events':'Event API unavailable');
    chart(events?.items);
    const failed = results.filter(r=>r.status==='rejected').length;
    set('refresh-status',failed ? `${failed} API(s) unavailable · ${new Date().toLocaleTimeString()}` : `Updated ${new Date().toLocaleTimeString()}`);
  } finally {
    busy = false; $('refresh').disabled = false;
    if (refreshQueued) { refreshQueued = false; void refresh(); }
  }
}

const resetDialog = $('reset-dialog');
let toastTimer;
function showToast(message, isError = false) {
  const toast = $('toast');
  toast.textContent = message;
  toast.classList.toggle('error', isError);
  toast.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { toast.hidden = true; }, 6000);
}
function showResetError(message) {
  const error = $('reset-error');
  error.textContent = message;
  error.hidden = false;
}
async function readResponse(response) {
  const text = await response.text();
  if (!text) return null;
  try { return JSON.parse(text); } catch { return null; }
}
function responseMessage(body, fallback) {
  return body?.error?.message || body?.message || fallback;
}
async function getCsrf() {
  const response = await fetch('/api/v1/admin/csrf', {cache:'no-store',credentials:'same-origin'});
  const body = await readResponse(response);
  if (!response.ok || !body?.token || !body?.headerName) {
    throw new Error(responseMessage(body, 'Could not establish a secure administrator session.'));
  }
  return body;
}
async function getAdminSession() {
  const response = await fetch('/api/v1/admin/session', {cache:'no-store',credentials:'same-origin'});
  const body = await readResponse(response);
  if (!response.ok) throw new Error(responseMessage(body, 'Could not check administrator access.'));
  return body;
}
function setResetLoading(loading) {
  $('reset-submit').disabled = loading;
  $('reset-cancel').disabled = loading;
  $('reset-analysis').disabled = loading;
  $('reset-spinner').hidden = !loading;
  $('reset-submit-label').textContent = loading ? 'Starting session…' : 'Reset Analysis';
  $('reset-dialog').setAttribute('aria-busy', String(loading));
}
async function performReset(event) {
  event.preventDefault();
  if (!$('reset-form').reportValidity()) return;
  $('reset-error').hidden = true;
  setResetLoading(true);
  try {
    let csrf = await getCsrf();
    let session = await getAdminSession();
    if (!session.resetEnabled) {
      $('admin-fields').hidden = true;
      $('admin-config-message').textContent = 'Reset is disabled until RANSOMGUARD_ADMIN_PASSWORD is configured and the server is restarted.';
      $('admin-config-message').hidden = false;
      throw new Error('Administrator access has not been configured on this server.');
    }
    if (!session.authenticated) {
      const login = await fetch('/api/v1/admin/login', {
        method:'POST', credentials:'same-origin', redirect:'manual',
        headers:{'Content-Type':'application/x-www-form-urlencoded;charset=UTF-8',[csrf.headerName]:csrf.token},
        body:new URLSearchParams({username:$('admin-username').value.trim(),password:$('admin-password').value})
      });
      const loginBody = await readResponse(login);
      if (!login.ok) throw new Error(responseMessage(loginBody, 'Administrator credentials were not accepted.'));
      csrf = await getCsrf();
    }
    const response = await fetch('/api/v1/analysis/reset', {
      method:'POST', credentials:'same-origin',
      headers:{[csrf.headerName]:csrf.token}
    });
    const body = await readResponse(response);
    if (!response.ok) {
      const fallback = response.status === 409
        ? 'Analysis work is still pending or running. Wait for it to finish, then retry.'
        : response.status === 401 || response.status === 403
          ? 'Administrator authentication expired or the security token is invalid. Reopen the dialog and try again.'
          : 'The analysis session could not be reset.';
      throw new Error(responseMessage(body, fallback));
    }
    resetDialog.close();
    $('reset-form').reset();
    $('admin-fields').hidden = false;
    $('admin-config-message').hidden = true;
    $('admin-password').value = '';
    showToast('New analysis session started. Previous evidence was preserved.');
    await refresh();
  } catch (error) {
    showResetError(error instanceof Error ? error.message : 'The analysis session could not be reset.');
  } finally {
    setResetLoading(false);
  }
}
$('refresh').addEventListener('click',refresh);
$('reset-analysis').addEventListener('click',() => {
  $('reset-error').hidden = true;
  $('admin-config-message').hidden = true;
  $('admin-fields').hidden = false;
  $('reset-form').reset();
  resetDialog.showModal();
});
$('reset-cancel').addEventListener('click',() => resetDialog.close());
$('reset-form').addEventListener('submit',performReset);
refresh(); setInterval(refresh,5000);
