'use strict';

// ---------- общие помощники ----------

const $ = (s, root = document) => root.querySelector(s);
const el = (tag, attrs = {}, ...children) => {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (v !== undefined && v !== null && v !== false) e.setAttribute(k, v === true ? '' : v);
  }
  for (const c of children.flat()) {
    if (c !== null && c !== undefined) e.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return e;
};

async function api(url, options) {
  const r = await fetch(url, options);
  const body = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(body.error || `Ошибка ${r.status}`);
  return body;
}

const fmt = (v, digits = 1) => v === null || v === undefined || Number.isNaN(v) ? '—'
  : Number(v).toLocaleString('ru-RU', { minimumFractionDigits: digits, maximumFractionDigits: digits });
const signed = (v, digits = 1) => (v > 0 ? '+' : '') + fmt(v, digits);
const pFmt = p => p < 0.001 ? '< 0,001' : fmt(p, 3);
const css = name => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

const COLORS = {
  SCENARIO: '#8a8f98',
  THERMOSTAT: '#d9822b',
  MPC: '#8b5cf6',
  PROPOSED: '#2563eb',
  PROPOSED_NO_SHIELD: '#0f9fb0',
  PROPOSED_NO_PREFERENCES: '#c2417a',
  PROPOSED_NO_IDENTIFICATION: '#a17a12',
  PROPOSED_NO_OCCUPANCY: '#4f8f2f',
  PROPOSED_NO_CORRELATION: '#b4532a',
  MPC_SHIELD: '#c084fc',
};
const color = id => COLORS[id] || '#888';

const METRICS = {
  COST: { title: 'Затраты, руб.', digits: 1 },
  SAVING: { title: 'Экономия, %', digits: 1 },
  DISCOMFORT: { title: 'Дискомфорт в сутки', digits: 2 },
  INTERVENTIONS: { title: 'Вмешательства в сутки', digits: 2 },
  VIOLATIONS: { title: 'Нарушения ограничений', digits: 0 },
  MS_PER_STEP: { title: 'мс на шаг', digits: 3 },
};

const state = { presets: [], strategies: [], charts: {}, polling: null, currentRun: null };

function chart(id, canvas, config) {
  if (state.charts[id]) state.charts[id].destroy();
  state.charts[id] = new Chart(canvas, config);
  return state.charts[id];
}

function baseOptions(extra = {}) {
  const grid = css('--border');
  const text = css('--muted');
  return Object.assign({
    responsive: true,
    maintainAspectRatio: false,
    animation: false,
    interaction: { mode: 'index', intersect: false },
    plugins: {
      legend: { labels: { color: text, boxWidth: 12, boxHeight: 12 } },
      tooltip: { callbacks: {} },
    },
    scales: {
      x: { grid: { color: grid }, ticks: { color: text } },
      y: { grid: { color: grid }, ticks: { color: text } },
    },
  }, extra);
}

// Вертикальная линия события смены режима жизни на суточных графиках.
const eventLine = {
  id: 'eventLine',
  afterDatasetsDraw(c, _args, opts) {
    if (opts.index === undefined || opts.index === null) return;
    const x = c.scales.x.getPixelForValue(opts.index);
    const { top, bottom } = c.chartArea;
    const g = c.ctx;
    g.save();
    g.strokeStyle = css('--bad');
    g.setLineDash([5, 4]);
    g.beginPath(); g.moveTo(x, top); g.lineTo(x, bottom); g.stroke();
    g.setLineDash([]);
    g.fillStyle = css('--bad');
    g.font = '12px system-ui';
    g.fillText(opts.label || 'событие', x + 4, top + 12);
    g.restore();
  },
};

// Полосы присутствия жильцов на графике суточного хода.
const occupancyBands = {
  id: 'occupancyBands',
  beforeDatasetsDraw(c, _args, opts) {
    const occ = opts.occupied;
    const hours = opts.hours;
    if (!occ || !hours) return;
    const { top, bottom } = c.chartArea;
    const g = c.ctx;
    g.save();
    g.fillStyle = css('--occupied');
    let start = -1;
    for (let i = 0; i <= occ.length; i++) {
      const on = i < occ.length && occ[i] === 1;
      if (on && start < 0) start = i;
      if (!on && start >= 0) {
        const x1 = c.scales.x.getPixelForValue(hours[start]);
        const x2 = c.scales.x.getPixelForValue(hours[Math.min(i, hours.length - 1)]);
        g.fillRect(x1, top, x2 - x1, bottom - top);
        start = -1;
      }
    }
    g.restore();
  },
};

// Отрезки ± стандартного отклонения над столбцами.
const errorBars = {
  id: 'errorBars',
  afterDatasetsDraw(c, _args, opts) {
    if (!opts.sd) return;
    const meta = c.getDatasetMeta(0);
    const g = c.ctx;
    g.save();
    g.strokeStyle = css('--text');
    g.lineWidth = 1.5;
    meta.data.forEach((bar, i) => {
      const mean = c.data.datasets[0].data[i];
      const sd = opts.sd[i];
      if (!sd) return;
      const y1 = c.scales.y.getPixelForValue(mean - sd);
      const y2 = c.scales.y.getPixelForValue(mean + sd);
      g.beginPath();
      g.moveTo(bar.x, y1); g.lineTo(bar.x, y2);
      g.moveTo(bar.x - 6, y1); g.lineTo(bar.x + 6, y1);
      g.moveTo(bar.x - 6, y2); g.lineTo(bar.x + 6, y2);
      g.stroke();
    });
    g.restore();
  },
};

Chart.register(eventLine, occupancyBands, errorBars);

// ---------- вкладки ----------

document.querySelectorAll('.tab').forEach(t => t.addEventListener('click', () => showView(t.dataset.view)));

function showView(view) {
  document.querySelectorAll('.tab').forEach(t => t.classList.toggle('active', t.dataset.view === view));
  $('#view-run').hidden = view !== 'run';
  $('#view-history').hidden = view !== 'history';
  if (view === 'history') loadHistory();
}

// ---------- настройка сценария ----------

async function init() {
  [state.presets, state.strategies] = await Promise.all([api('/api/presets'), api('/api/strategies')]);
  const sel = $('#preset');
  for (const p of state.presets) sel.append(el('option', { value: p.id, text: p.name }));
  sel.addEventListener('change', applyPreset);
  $('#repeats').addEventListener('input', updateRepeatsHint);
  $('#start').addEventListener('click', start);
  $('#cancel').addEventListener('click', cancel);
  applyPreset();
}

function applyPreset() {
  const p = state.presets.find(x => x.id === $('#preset').value);
  if (!p) return;
  $('#days').value = p.evalDays;
  $('#seed').value = p.seed;
  const info = $('#preset-info');
  info.replaceChildren(
    el('div', { text: p.description || '' }),
    el('div', { class: 'tags' },
      el('span', { class: 'chip', text: `${p.evalDays} сут.` }),
      el('span', { class: 'chip', text: `зоны: ${p.zones.join(', ')}` }),
      p.event && p.event !== 'Без смены режима' ? el('span', { class: 'chip event', text: p.event }) : null,
      ...(p.tags || []).map(t => el('span', { class: 'chip', text: t }))));

  const chosen = new Set((p.strategies || []).map(s => s.toUpperCase()));
  chosen.add('SCENARIO');
  const list = $('#strategy-list');
  list.replaceChildren();
  let group = null;
  for (const s of state.strategies) {
    const g = s.ablation ? 'Абляционные варианты метода' : 'Сравниваемые методы';
    if (g !== group) { list.append(el('div', { class: 'group', text: g })); group = g; }
    const box = el('input', { type: 'checkbox', value: s.id, checked: chosen.has(s.id),
      disabled: s.id === 'SCENARIO' });
    list.append(el('label', {}, box, el('span', { class: 'swatch', style: `background:${color(s.id)}` }),
      el('span', {}, s.title, el('span', { class: 'desc', text: s.id === 'SCENARIO'
        ? 'Базовый уровень E_base, выполняется всегда' : s.description }))));
  }
  updateRepeatsHint();
}

function updateRepeatsHint() {
  const n = Number($('#repeats').value) || 1;
  const hint = $('#repeats-hint');
  hint.classList.toggle('warn', n > 1 && n < 6);
  hint.textContent = n <= 1 ? 'Одиночный прогон с графиками суточного хода'
    : n < 6 ? 'При n < 6 критерий Уилкоксона не может дать p < 0,05'
      : `Серия: зёрна ${$('#seed').value}…${Number($('#seed').value) + n - 1}`;
}

function showError(msg) {
  const e = $('#error');
  e.hidden = !msg;
  e.textContent = msg || '';
}

async function start() {
  showError(null);
  const strategies = [...document.querySelectorAll('#strategy-list input:checked')].map(i => i.value);
  const body = {
    presetId: $('#preset').value,
    days: Number($('#days').value),
    seed: Number($('#seed').value),
    repeats: Number($('#repeats').value) || 1,
    strategies,
  };
  try {
    const started = await api('/api/runs', {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
    });
    state.currentRun = started;
    $('#start').disabled = true;
    $('#cancel').hidden = false;
    $('#progress').hidden = false;
    poll();
  } catch (e) {
    showError(e.message);
  }
}

async function cancel() {
  if (state.currentRun) await api(`/api/progress/${state.currentRun.id}/cancel`, { method: 'POST' }).catch(() => {});
}

async function poll() {
  clearTimeout(state.polling);
  const run = state.currentRun;
  let p;
  try {
    p = await api(`/api/progress/${run.id}`);
  } catch (e) {
    finish(e.message);
    return;
  }
  $('#progress-msg').textContent = p.series ? p.message || 'В очереди' : (p.status === 'QUEUED' ? 'В очереди' : 'Моделирование');
  $('#progress-pct').textContent = `${Math.round(p.percent)} %`;
  $('#progress-bar').style.width = `${p.percent}%`;
  $('#progress-strategies').replaceChildren(...p.strategies.map(s =>
    el('div', {}, el('span', { text: s.title }), el('span', { text: `${s.day}/${s.days} сут.` }))));
  if (p.status === 'DONE') {
    finish();
    if (run.series) showSeries(await api(`/api/series/${run.id}`));
    else showSingle(await api(`/api/runs/${run.id}`), true);
  } else if (p.status === 'FAILED' || p.status === 'CANCELLED') {
    finish(p.status === 'FAILED' ? p.message : 'Эксперимент остановлен');
  } else {
    state.polling = setTimeout(poll, 400);
  }
}

function finish(error) {
  $('#start').disabled = false;
  $('#cancel').hidden = true;
  $('#progress').hidden = true;
  if (error) showError(error);
}

// ---------- одиночный эксперимент ----------

function panel(title, ...content) {
  return el('section', { class: 'panel' }, title ? el('h2', { text: title }) : null, ...content);
}

function nameCell(id, title) {
  return el('td', {}, el('span', { class: 'name-cell' },
    el('span', { class: 'swatch', style: `background:${color(id)};margin-top:0` }), title));
}

function delta(value, base) {
  return base ? (value - base) / Math.abs(base) * 100 : 0;
}

function kpi(label, value, sub, good) {
  return el('div', { class: 'kpi' }, el('div', { class: 'label', text: label }),
    el('div', { class: `value ${good === undefined ? '' : good ? 'good' : 'bad'}`, text: value }),
    el('div', { class: 'sub', text: sub }));
}

function showSingle(r, live) {
  showView('run');
  $('#empty').hidden = true;
  $('#series').hidden = true;
  const root = $('#single');
  root.hidden = false;
  root.replaceChildren();

  const proposed = r.strategies.find(s => s.id === 'PROPOSED');
  const base = r.strategies.find(s => s.id === 'SCENARIO');
  root.append(el('div', { class: 'result-head' },
    el('h2', { text: r.presetName }),
    el('span', { class: 'meta', text: `${r.evalDays} сут., зерно ${r.config?.simulation?.seed ?? '—'}`
        + `${r.eventTitle && r.eventDay !== undefined ? `, ${r.eventTitle} с ${r.eventDay + 1}-х суток` : ''}`
        + ` · ${fmt(r.durationSeconds, 1)} с` })));

  if (proposed && base) {
    root.append(el('div', { class: 'kpis' },
      kpi('Экономия стоимости энергии', `${signed(proposed.savingPercent)} %`,
        `${fmt(proposed.cost, 0)} против ${fmt(base.cost, 0)} руб.`, proposed.savingPercent >= 0),
      kpi('Дискомфорт', `${signed(delta(proposed.discomfortPerDay, base.discomfortPerDay), 0)} %`,
        `${fmt(proposed.discomfortPerDay, 2)} против ${fmt(base.discomfortPerDay, 2)} в сутки`,
        proposed.discomfortPerDay <= base.discomfortPerDay),
      kpi('Ручные вмешательства', `${signed(delta(proposed.interventionsPerDay, base.interventionsPerDay), 0)} %`,
        `${fmt(proposed.interventionsPerDay, 2)} против ${fmt(base.interventionsPerDay, 2)} в сутки`,
        proposed.interventionsPerDay <= base.interventionsPerDay),
      kpi('Нарушения ограничений', String(proposed.violations),
        `у сценариев ${base.violations}`, proposed.violations === 0)));
  }

  const head = ['Стратегия', 'Затраты, руб.', 'ΔE, %', 'Электро, кВт·ч', 'Тепло, кВт·ч', 'Дискомфорт/сут',
    'Вмеш./сут', 'Нарушения', 'τ_ad, сут', 'мс/шаг'];
  const tbody = el('tbody');
  for (const s of r.strategies) {
    tbody.append(el('tr', { class: s.id === 'PROPOSED' ? 'proposed' : '' }, nameCell(s.id, s.title),
      el('td', { class: 'num', text: fmt(s.cost, 1) }),
      el('td', { class: 'num', text: signed(s.savingPercent) }),
      el('td', { class: 'num', text: fmt(s.electricKwh, 0) }),
      el('td', { class: 'num', text: fmt(s.heatKwh, 0) }),
      el('td', { class: 'num', text: fmt(s.discomfortPerDay, 2) }),
      el('td', { class: 'num', text: fmt(s.interventionsPerDay, 2) }),
      el('td', { class: 'num', text: String(s.violations) }),
      el('td', { class: 'num', text: !s.adaptationApplicable ? '—'
          : s.adaptationDays === undefined || s.adaptationDays === null ? 'нет' : String(s.adaptationDays) }),
      el('td', { class: 'num', text: fmt(s.msPerStep, 3) })));
  }
  root.append(panel('Критерии качества', el('div', { class: 'table-wrap' },
    el('table', { class: 'data' }, el('thead', {}, el('tr', {}, head.map((h, i) =>
      el('th', { class: i ? 'num' : '', text: h })))), tbody)),
    el('p', { class: 'note', text: 'ΔE — экономия стоимости энергии относительно сценарного управления; '
        + 'τ_ad — время адаптации после смены режима жизни («нет» — уровень вмешательств не восстановился).' })));

  if (r.conclusions?.length) {
    root.append(panel('Выводы', el('ul', { class: 'conclusions' }, r.conclusions.map(c => el('li', { text: c })))));
  }

  root.append(dailyPanel(r));
  root.append(tracePanel(r, live));
  if (proposed?.insights) root.append(...insightPanels(r, proposed));
}

function dailyPanel(r) {
  const canvas = el('canvas');
  const metrics = [
    ['dailyCost', 'Стоимость, руб.'],
    ['dailyDiscomfort', 'Дискомфорт'],
    ['dailyInterventions', 'Вмешательства'],
    ['dailyViolations', 'Нарушения'],
  ];
  const seg = el('div', { class: 'seg' });
  const draw = key => {
    seg.querySelectorAll('button').forEach(b => b.classList.toggle('active', b.dataset.key === key));
    const labels = r.strategies[0][key].map((_, i) => i + 1);
    chart('daily', canvas, {
      type: 'line',
      data: {
        labels,
        datasets: r.strategies.map(s => ({
          label: s.title, data: s[key], borderColor: color(s.id), backgroundColor: color(s.id),
          borderWidth: s.id === 'PROPOSED' ? 2.5 : 1.5, pointRadius: 0, tension: 0.2,
        })),
      },
      options: baseOptions({
        plugins: Object.assign(baseOptions().plugins, {
          eventLine: { index: r.eventDay !== undefined && r.eventDay !== null ? r.eventDay : null,
            label: r.eventTitle },
        }),
        scales: {
          x: { title: { display: true, text: 'Сутки', color: css('--muted') }, grid: { color: css('--border') },
            ticks: { color: css('--muted') } },
          y: { beginAtZero: true, grid: { color: css('--border') }, ticks: { color: css('--muted') } },
        },
      }),
    });
  };
  for (const [key, title] of metrics) {
    seg.append(el('button', { 'data-key': key, text: title, onclick: () => draw(key) }));
  }
  const p = panel(null, el('div', { class: 'chart-head' }, el('h2', { text: 'Показатели по суткам' }), seg),
    el('div', { class: 'chart-box' }, canvas));
  requestAnimationFrame(() => draw('dailyInterventions'));
  return p;
}

function tracePanel(r, live) {
  const canvas = el('canvas');
  const note = el('p', { class: 'note' });
  const zone = el('select', {}, r.zoneNames.map((z, i) => el('option', { value: i, text: z })));
  const from = el('input', { type: 'number', min: 1, max: r.evalDays, value: 1, style: 'width:70px' });
  const days = el('select', {}, [1, 2, 3, 7].map(d => el('option', { value: d, text: `${d} сут.`, selected: d === 3 })));
  const setpoints = el('input', { type: 'checkbox' });
  const box = el('div', { class: 'chart-box tall' }, canvas);

  const load = async () => {
    try {
      const t = await api(`/api/runs/${r.runId}/trace?zone=${zone.value}&from=${Number(from.value) - 1}&days=${days.value}`);
      const datasets = [{
        label: 'Истинное предпочтение', data: t.preference.map((v, i) => ({ x: t.hours[i], y: v })),
        borderColor: css('--text'), borderDash: [6, 4], borderWidth: 1.5, pointRadius: 0,
      }];
      for (const s of t.strategies) {
        datasets.push({
          label: s.title, data: s.temp.map((v, i) => ({ x: t.hours[i], y: v })), borderColor: color(s.id),
          borderWidth: s.id === 'PROPOSED' ? 2.2 : 1.2, pointRadius: 0,
        });
        if (setpoints.checked) {
          datasets.push({
            label: `${s.title}: уставка`, data: s.setpoint.map((v, i) => ({ x: t.hours[i], y: Number.isNaN(v) ? null : v })),
            borderColor: color(s.id), borderDash: [2, 3], borderWidth: 1, pointRadius: 0, stepped: true,
          });
        }
      }
      datasets.push({
        label: 'Наружная температура', data: t.outdoor.map((v, i) => ({ x: t.hours[i], y: v })),
        borderColor: '#7aa7c7', borderWidth: 1, pointRadius: 0, yAxisID: 'y2',
      });
      const grid = css('--border');
      const text = css('--muted');
      chart('trace', canvas, {
        type: 'line',
        data: { datasets },
        options: baseOptions({
          parsing: false,
          plugins: Object.assign(baseOptions().plugins, {
            occupancyBands: { occupied: t.occupied, hours: t.hours },
            tooltip: { callbacks: { title: items => hourLabel(items[0].parsed.x) } },
          }),
          scales: {
            x: { type: 'linear', min: t.hours[0], max: t.hours[t.hours.length - 1], grid: { color: grid },
              ticks: { color: text, stepSize: 6, callback: hourLabel } },
            y: { title: { display: true, text: 'Температура в зоне, °C', color: text }, grid: { color: grid },
              ticks: { color: text } },
            y2: { position: 'right', title: { display: true, text: 'Наружная, °C', color: text },
              grid: { drawOnChartArea: false }, ticks: { color: text } },
          },
        }),
      });
      note.textContent = 'Затенённые интервалы — присутствие жильцов в зоне. Пунктир — истинное предпочтение, '
        + 'которое системе управления неизвестно.';
    } catch (e) {
      box.replaceChildren(el('p', { class: 'note', text: e.message }));
    }
  };
  [zone, from, days, setpoints].forEach(c => c.addEventListener('change', load));

  const p = panel(null, el('div', { class: 'chart-head' }, el('h2', { text: 'Суточный ход температуры' }),
    el('div', { class: 'controls' }, zone, el('span', { text: 'с суток' }), from, days,
      el('label', {}, setpoints, ' уставки'))), box, note);
  if (live) requestAnimationFrame(load);
  else box.replaceChildren(el('p', { class: 'note',
    text: 'Пошаговые ряды хранятся только для экспериментов текущего сеанса работы программы. '
      + 'Запустите эксперимент заново, чтобы увидеть суточный ход.' }));
  return p;
}

function hourLabel(h) {
  const day = Math.floor(h / 24) + 1;
  const hh = Math.round(h % 24);
  return `${day} сут ${String(hh).padStart(2, '0')}:00`;
}

function insightPanels(r, s) {
  const ins = s.insights;
  const out = [];

  if (ins.preferences?.length) {
    const tb = el('tbody', {}, ins.preferences.map(p => el('tr', {},
      el('td', { text: p.zone }), el('td', { text: p.mode }),
      el('td', { class: 'num', text: `${fmt(p.estimate, 1)} ± ${fmt(p.sigma, 2)}` }),
      el('td', { class: 'num', text: p.truth === undefined || p.truth === null ? '—' : fmt(p.truth, 1) }),
      el('td', { class: 'num', text: p.truth === undefined || p.truth === null ? '—' : signed(p.estimate - p.truth, 2) }))));
    out.push(panel('Модель предпочтений: оценки фильтра Калмана', el('div', { class: 'table-wrap log' },
      el('table', { class: 'data' }, el('thead', {}, el('tr', {},
        el('th', { text: 'Зона' }), el('th', { text: 'Режим' }), el('th', { class: 'num', text: 'Оценка μ ± σ, °C' }),
        el('th', { class: 'num', text: 'Истинное, °C' }), el('th', { class: 'num', text: 'Ошибка, °C' }))), tb))));
  }

  const row = [];
  if (ins.thermalModel?.length) {
    const tb = el('tbody', {}, ins.thermalModel.map(t => el('tr', {},
      el('td', { text: t.zone }),
      el('td', { class: 'num', text: `${fmt(t.resistancePrior, 1)} → ${fmt(t.resistance, 1)}` }),
      el('td', { class: 'num', text: fmt(t.resistanceTrue, 1) }),
      el('td', { class: 'num', text: `${fmt(t.capacityPrior, 2)} → ${fmt(t.capacity, 2)}` }),
      el('td', { class: 'num', text: fmt(t.capacityTrue, 2) }))));
    row.push(panel('Идентификация тепловой модели (РМНК)', el('div', { class: 'table-wrap' },
      el('table', { class: 'data' }, el('thead', {}, el('tr', {}, el('th', { text: 'Зона' }),
        el('th', { class: 'num', text: 'R паспорт → оценка' }), el('th', { class: 'num', text: 'R истинное' }),
        el('th', { class: 'num', text: 'C паспорт → оценка' }), el('th', { class: 'num', text: 'C истинное' }))), tb)),
      el('p', { class: 'note', text: `Щит скорректировал команды ${ins.shieldCorrections ?? 0} раз, `
          + `арбитр мощности — ${ins.arbiterCorrections ?? 0}; планов на шаг: ${ins.plansPerStep ?? '—'}.` })));
  }
  if (ins.lambdaByDay?.length) {
    const canvas = el('canvas');
    row.push(panel('Вес дискомфорта λ по суткам', el('div', { class: 'chart-box' }, canvas)));
    requestAnimationFrame(() => chart('lambda', canvas, {
      type: 'line',
      data: { labels: ins.lambdaByDay.map((_, i) => i + 1), datasets: [{
        label: 'λ', data: ins.lambdaByDay, borderColor: color('PROPOSED'), pointRadius: 0, borderWidth: 2 }] },
      options: baseOptions({ plugins: Object.assign(baseOptions().plugins, { legend: { display: false },
        eventLine: { index: r.eventDay ?? null, label: r.eventTitle } }) }),
    }));
  }
  if (row.length) out.push(el('div', { class: 'two' }, row));

  if (ins.explanations?.length) {
    const filter = el('input', { type: 'text', placeholder: 'Фильтр по тексту или устройству', style: 'max-width:280px' });
    const onlyShield = el('input', { type: 'checkbox' });
    const tb = el('tbody');
    const render = () => {
      const q = filter.value.trim().toLowerCase();
      const rows = ins.explanations.filter(e => (!onlyShield.checked || e.shield)
        && (!q || `${e.device} ${e.text}`.toLowerCase().includes(q)));
      tb.replaceChildren(...rows.slice(0, 300).map(e => el('tr', {},
        el('td', { text: e.time }), el('td', { text: e.device }),
        el('td', { text: `${e.from} → ${e.to}` }),
        el('td', {}, e.shield ? el('span', { class: 'badge bad', text: 'щит' }) : ''),
        el('td', { class: 'wrap', text: e.text }))));
    };
    filter.addEventListener('input', render);
    onlyShield.addEventListener('change', render);
    render();
    out.push(panel(null, el('div', { class: 'chart-head' }, el('h2', { text: 'Журнал объяснений решений' }),
      el('div', { class: 'controls' }, filter, el('label', {}, onlyShield, ' только щит'))),
      el('div', { class: 'table-wrap log' }, el('table', { class: 'data' }, el('thead', {}, el('tr', {},
        el('th', { text: 'Время' }), el('th', { text: 'Устройство' }), el('th', { text: 'Команда' }), el('th'),
        el('th', { text: 'Объяснение' }))), tb))));
  }
  return out;
}

// ---------- серия повторений ----------

function showSeries(s) {
  showView('run');
  $('#empty').hidden = true;
  $('#single').hidden = true;
  const root = $('#series');
  root.hidden = false;
  root.replaceChildren();
  const n = s.seeds.length;

  root.append(el('div', { class: 'result-head' }, el('h2', { text: `${s.presetName}: серия из ${n} повторений` }),
    el('span', { class: 'meta', text: `${s.evalDays} сут., зёрна ${s.seeds[0]}…${s.seeds[n - 1]} · ${fmt(s.durationSeconds, 1)} с` })));

  const shown = ['COST', 'SAVING', 'DISCOMFORT', 'INTERVENTIONS', 'VIOLATIONS'];
  const tb = el('tbody');
  for (const st of s.strategies) {
    const cells = shown.map(m => {
      const x = st.summary[m];
      const d = METRICS[m].digits;
      return el('td', { class: 'num', title: `95 % ДИ: ±${fmt(x.ci95, d)}; мин. ${fmt(x.min, d)}, макс. ${fmt(x.max, d)}`,
        text: `${fmt(x.mean, d)} ± ${fmt(x.sd, d)}` });
    });
    tb.append(el('tr', { class: st.id === 'PROPOSED' ? 'proposed' : '' }, nameCell(st.id, st.title), cells,
      el('td', { class: 'num', text: adaptationText(st) })));
  }
  root.append(panel('Среднее ± стандартное отклонение по повторениям', el('div', { class: 'table-wrap' },
    el('table', { class: 'data' }, el('thead', {}, el('tr', {}, el('th', { text: 'Стратегия' }),
      shown.map(m => el('th', { class: 'num', text: METRICS[m].title })), el('th', { class: 'num', text: 'τ_ad, сут' }))), tb)),
    el('p', { class: 'note', text: 'Наведите курсор на значение, чтобы увидеть 95 % доверительный интервал среднего, '
        + 'минимум и максимум. τ_ad — среднее по повторениям, в скобках — число повторений без адаптации.' })));

  if (s.comparisons.length) {
    const ctb = el('tbody', {}, s.comparisons.map(c => {
      const sig = c.pWilcoxon < s.alpha;
      const better = c.meanDiff < 0;
      const d = METRICS[c.metric].digits;
      return el('tr', {}, nameCell(c.strategyId, c.strategyTitle), el('td', { text: METRICS[c.metric].title }),
        el('td', { class: 'num', text: signed(c.meanDiff, Math.max(d, 1)) }),
        el('td', { class: 'num', text: `${signed(c.relativeDiffPercent)} %` }),
        el('td', { class: 'num', text: `${c.wins}/${c.runs}` }),
        el('td', { class: 'num', text: pFmt(c.pWilcoxon) }),
        el('td', { class: 'num', text: pFmt(c.pStudent) }),
        el('td', {}, el('span', { class: `badge ${!sig ? 'neutral' : better ? 'good' : 'bad'}`,
          text: !sig ? 'не значимо' : better ? 'метод лучше' : 'метод хуже' })));
    }));
    root.append(panel('Предлагаемый метод против других стратегий', el('div', { class: 'table-wrap' },
      el('table', { class: 'data' }, el('thead', {}, el('tr', {}, ['Стратегия', 'Критерий', 'Разность', 'Δ, %',
        'Лучше', 'p, Уилк.', 'p, Стьюд.', ''].map((h, i) =>
        el('th', { class: i >= 2 && i <= 6 ? 'num' : '', text: h })))), ctb)),
      el('p', { class: 'note', text: `Разность «метод − стратегия» средних по повторениям; для всех критериев меньше — лучше. `
          + `«Лучше» — в скольких повторениях метод строго лучше. p — парные критерии знаковых рангов Уилкоксона `
          + `и Стьюдента; значимость оценивается по Уилкоксону при α = ${fmt(s.alpha, 2)}.` })));
  }

  const canvas = el('canvas');
  const seg = el('div', { class: 'seg' });
  const draw = m => {
    seg.querySelectorAll('button').forEach(b => b.classList.toggle('active', b.dataset.key === m));
    chart('seriesBars', canvas, {
      type: 'bar',
      data: { labels: s.strategies.map(x => x.title), datasets: [{
        label: METRICS[m].title, data: s.strategies.map(x => x.summary[m].mean),
        backgroundColor: s.strategies.map(x => color(x.id)), borderRadius: 4, maxBarThickness: 56 }] },
      options: baseOptions({
        plugins: Object.assign(baseOptions().plugins, { legend: { display: false },
          errorBars: { sd: s.strategies.map(x => x.summary[m].sd) } }),
      }),
    });
  };
  for (const m of ['COST', 'DISCOMFORT', 'INTERVENTIONS', 'VIOLATIONS']) {
    seg.append(el('button', { 'data-key': m, text: METRICS[m].title, onclick: () => draw(m) }));
  }
  root.append(panel(null, el('div', { class: 'chart-head' }, el('h2', { text: 'Средние значения' }), seg),
    el('div', { class: 'chart-box' }, canvas),
    el('p', { class: 'note', text: 'Отрезки над столбцами — ± стандартное отклонение по повторениям.' })));
  requestAnimationFrame(() => draw('DISCOMFORT'));
}

function adaptationText(st) {
  if (!st.adaptationApplicable) return '—';
  const ok = st.adaptationDays.filter(d => d !== null && d !== undefined);
  const failed = st.adaptationDays.length - ok.length;
  const mean = ok.length ? fmt(ok.reduce((a, b) => a + b, 0) / ok.length, 1) : 'нет';
  return failed ? `${mean} (${failed} нет)` : mean;
}

// ---------- история ----------

async function loadHistory() {
  const [series, runs] = await Promise.all([api('/api/series'), api('/api/runs')]);
  $('#series-history').replaceChildren(...(series.length ? series.map(s => el('tr', { class: 'clickable',
    onclick: async () => showSeries(await api(`/api/series/${s.seriesId}`)) },
    el('td', { text: s.seriesId }), el('td', { text: s.presetName }),
    el('td', { class: 'num', text: String(s.repeats) }), el('td', { class: 'num', text: String(s.evalDays) }),
    el('td', { class: 'num', text: fmt(s.durationSeconds, 1) }))) : [emptyRow(5)]));
  $('#run-history').replaceChildren(...(runs.length ? runs.map(r => el('tr', { class: 'clickable',
    onclick: async () => {
      const res = await api(`/api/runs/${r.runId}`);
      showSingle(res, true);
    } },
    el('td', { text: r.runId }), el('td', { text: r.presetName }),
    el('td', { text: (r.finishedAt || '').replace('T', ' ').slice(0, 19) }),
    el('td', { class: 'num', text: r.proposedSaving === undefined ? '—' : signed(r.proposedSaving) }),
    el('td', { class: 'num', text: r.proposedInterventions === undefined ? '—' : fmt(r.proposedInterventions, 2) })))
    : [emptyRow(5)]));
}

function emptyRow(cols) {
  return el('tr', {}, el('td', { colspan: cols, class: 'note', text: 'Пока пусто' }));
}

init().catch(e => showError(`Не удалось загрузить данные: ${e.message}`));
