'use strict';

/*
 * The report page of an ended operation (report.html?operation=<id>): GET /api/operations/{id}/report, rendered
 * as headings and tables, so the browser prints it as it is (report.css). Read only.
 */
(() => {
	const Ui = window.OtonomUi;
	const Logic = window.OtonomOperationLogic;
	const ALARM_LABELS = {
		LINK: 'Bağlantı',
		LOW_BATTERY: 'Düşük batarya',
		GPS_DEGRADED: 'GPS zayıf',
		LOW_ALTITUDE: 'Alçak irtifa',
		GEOFENCE_VIOLATION: 'Yasak bölge ihlali',
		GEOFENCE_PREDICTED: 'Yasak bölgeye yaklaşma',
		FENCE_BREACH: 'Otopilot sınırı ihlali',
		TERRAIN_CLEARANCE: 'Araziye yakınlık',
		ROUTE_DEVIATION: 'Rotadan sapma',
		BINGO: 'Dönüş bataryası',
		HOME_UNREACHABLE: 'Eve ulaşamaz',
		COLLISION_RISK: 'Çarpışma riski',
		GPS_SPOOFING: 'GPS sahteciliği',
	};
	const SEVERITY_LABELS = { CRITICAL: 'Kritik', WARNING: 'Uyarı' };

	const mainEl = document.querySelector('.report');
	const id = Number(new URLSearchParams(location.search).get('operation'));

	function element(tag, text, className) {
		const el = document.createElement(tag);
		if (text !== undefined) {
			el.textContent = text;
		}
		if (className) {
			el.className = className;
		}
		return el;
	}

	const dateText = (iso) => (iso ? new Date(iso).toLocaleString('tr-TR') : '—');
	const number = (value, digits, unit) => (value == null ? '—' : `${Ui.formatNumber(value, digits)} ${unit}`);
	const distance = (m) => (m == null ? '—' : m < 1000 ? number(m, 0, 'm') : number(m / 1000, 2, 'km'));
	const duration = (seconds) => Logic.formatElapsed(seconds * 1000).slice(2);
	const percent = (value) => (value == null ? '—' : `%${value}`);

	/** numeric: the indexes of the columns set in the mono font. */
	function table(headers, rows, numeric = []) {
		const tableEl = element('table');
		const head = element('tr');
		headers.forEach((text) => head.append(element('th', Ui.upper(text))));
		const thead = element('thead');
		thead.append(head);
		const body = element('tbody');
		rows.forEach((cells) => {
			const row = element('tr');
			cells.forEach((text, i) => row.append(element('td', text, numeric.includes(i) ? 'num' : undefined)));
			body.append(row);
		});
		tableEl.append(thead, body);
		return tableEl;
	}

	function section(title, content, empty) {
		const el = element('section');
		el.append(element('h2', Ui.upper(title)), content ?? element('p', empty, 'empty'));
		return el;
	}

	function facts(pairs) {
		const list = element('dl');
		pairs.forEach(([term, value]) => list.append(element('dt', Ui.upper(term)), element('dd', value)));
		return list;
	}

	function render(report) {
		const approval = report.approval;
		const header = element('header');
		header.append(element('h1', report.name),
			element('p', report.objective ?? '', 'objective'),
			facts([
				['Durum', Logic.STATUS_LABELS[report.status] ?? report.status],
				['Başlangıç', dateText(report.startedAt)],
				['Bitiş', dateText(report.endedAt)],
				['Süre', duration(report.durationSeconds)],
				['Duraklatma', duration(report.pausedSeconds)],
				['Planlanan başlangıç', report.plannedStartAt
					? `${dateText(report.plannedStartAt)}${report.autoStart ? ' (otomatik)' : ''}` : '—'],
			]));

		const approvalRows = [
			['Onaya gönderen', approval?.submittedBy, approval?.submittedAt],
			['Onaylayan', approval?.approvedBy, approval?.approvedAt],
		].filter(([, by]) => by).map(([step, by, at]) => [step, by, dateText(at)]);

		const drones = report.drones.map((d) => [`IHA-${d.droneId}`, distance(d.distanceM),
			number(d.maxAltRelM, 0, 'm'), number(d.maxAltMslM, 0, 'm'), percent(d.batteryStartPercent),
			percent(d.batteryEndPercent), percent(d.batteryUsedPercent)]);

		mainEl.replaceChildren(header,
			section('Onay', approvalRows.length > 0 ? table(['Adım', 'Ad', 'Zaman'], approvalRows, [2]) : null,
				'Onay kaydı yok (onay akışından önceki operasyon)'),
			section('İHA\'lar', drones.length > 0 ? table(['İHA', 'Uçulan yol', 'En yüksek (eve göre)',
				'En yüksek (MSL)', 'Batarya başta', 'Batarya sonda', 'Harcanan'], drones, [1, 2, 3, 4, 5, 6]) : null,
				'Operasyonda İHA yoktu'),
			section('Alarmlar', report.alarms.length > 0 ? table(['Tür', 'Seviye', 'Adet'],
				report.alarms.map((a) => [ALARM_LABELS[a.type] ?? a.type, SEVERITY_LABELS[a.severity] ?? a.severity,
					String(a.count)]), [2]) : null, 'Alarm yok'),
			section('Komutlar', report.commands.length > 0 ? table(['Zaman', 'İHA', 'Komut', 'Veren', 'Sonuç', 'Ayrıntı'],
				report.commands.map((c) => [dateText(c.at), `IHA-${c.droneId}`,
					window.OtonomCommands.TYPE_LABELS[c.type] ?? c.type,
					c.issuedBy ?? 'otomatik', c.status,
					c.status === 'kabul edildi' ? '' : c.detail ?? '']), [0]) : null, 'Komut yok'),
			section('Durum zaman çizelgesi', report.timeline.length > 0 ? table(['Zaman', 'Olay', 'Yapan'],
				report.timeline.map((e) => [dateText(e.at), e.summary, e.actor ?? '']), [0]) : null, 'Kayıt yok'),
			element('p', 'Uçulan yol, 1 Hz konum örneklerinden hesaplanan yatay mesafedir; 10 saniyeden uzun veri '
				+ 'boşlukları katılmaz. — : kaydedilmemiş.', 'note'));

		document.title = `Otonom C3 — ${report.name} raporu`;
		const replayEl = document.querySelector('.report-replay');
		replayEl.href = `index.html?replay=${report.operationId}`;
		replayEl.hidden = false;
		const printEl = document.querySelector('.report-print');
		printEl.disabled = false;
		printEl.title = 'Tarayıcının yazdırma penceresinden PDF olarak kaydedilebilir';
	}

	function fail(message) {
		mainEl.replaceChildren(element('p', `Rapor açılamadı: ${message}`, 'report-status'));
		document.querySelector('.report-print').title = 'Rapor açılamadı';
	}

	async function load() {
		if (!Number.isInteger(id) || id <= 0) {
			fail('Adreste operasyon kimliği yok');
			return;
		}
		let response;
		try {
			response = await window.OtonomAuth.fetch(`/api/operations/${id}/report`);
		} catch {
			fail('Sunucuya ulaşılamadı');
			return;
		}
		const answer = await response.json().catch(() => null);
		if (!response.ok || answer === null) {
			fail(answer?.detail ?? `HTTP ${response.status}`);
			return;
		}
		render(answer);
	}

	document.querySelector('.report-print').addEventListener('click', () => window.print());
	load();
})();
