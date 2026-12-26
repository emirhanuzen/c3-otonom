'use strict';

/*
 * The simulator faults in effect on a drone (the core's live state simFaults, only in the sim profile), as the
 * test page (test.js) and the map (map.js) show them, and the test page's on/off buttons. No DOM, so it can be
 * tested on its own (src/test/resources/js/sim-fault-logic.test.js, run by SimFaultLogicJsTest). Exposed as
 * window.OtonomSimFaults (globalThis.OtonomSimFaults outside a browser).
 *
 * simFaults comes from the edge adapter, which reads the SITL parameters when it connects and after every FAULT_*
 * command: { batteryDrain, batteryDrainFactor, batteryCapacityLimited, batteryCapacityAh, gpsLoss, lowRtlAltitude,
 * rtlAltitudeM, gpsSpoofing }, each null when unknown; the whole object is null when nothing could be read.
 */
(function (root) {
	/** The label of FAULT_RESET everywhere (test page button, command history, toasts). */
	const RESET_LABEL = 'Tüm arızaları kapat ve bataryayı doldur';

	/** The text of a button whose command is on its way (DESIGN.md: upper case on the page). */
	const SENDING_TEXT = 'Uygulanıyor…';
	const SENDING_TITLE = 'Komut uygulanıyor, adaptörden yeni durum bekleniyor';
	/** simFaults not received yet (the adapter has not read the SITL parameters, or is an older one). */
	const WAITING_TITLE = 'Adaptörden durum bekleniyor';
	const UNKNOWN_TITLE = 'Adaptör bu arızanın SITL parametresini okuyamadı';
	const NOT_ONLINE_TITLE = 'İHA çevrimiçi değil, komut gönderilemez';
	/**
	 * After the command is ACCEPTED the adapter reads the parameters again and the next telemetry carries them;
	 * if the state has not turned by then, the button stops waiting and shows what simFaults says.
	 */
	const SETTLE_MS = 10000;

	/**
	 * key: the simFaults field; badge: the short name in "SİM ARIZASI: …"; label(faults): the name with its value;
	 * description: what it does, whether it lasts, how it goes off (one line).
	 */
	const FAULTS = [
		{
			key: 'batteryDrain',
			badge: 'Boşaltma',
			label: (f) => (f?.batteryDrainFactor != null && f.batteryDrain
				? `Batarya boşaltma ×${formatFactor(f.batteryDrainFactor)}` : 'Batarya boşaltma'),
			description: 'Akım ölçeğini (BATT_AMP_PERVLT 17 → 68) büyütür, batarya yüzdesi 4 kat hızlı düşer. '
				+ 'Kalıcıdır, SITL yeniden başlasa da sürer; "Boşaltmayı durdur" 17\'ye döndürür (batarya dolmaz), '
				+ `"${RESET_LABEL}" kapatır ve doldurur.`,
		},
		{
			key: 'batteryCapacityLimited',
			badge: 'Kapasite',
			label: (f) => (f?.batteryCapacityAh != null && f.batteryCapacityLimited
				? `Sınırlı batarya kapasitesi ${formatFactor(f.batteryCapacityAh)} Ah` : 'Sınırlı batarya kapasitesi'),
			description: 'SITL\'in sanal paketi (SIM_BATT_CAP_AH) sınırlı: gerilim çöker, motor güç kaybeder. '
				+ 'Düğmesi yoktur, eski bir boşaltmadan kalır. Kalıcıdır; satırdaki "düzelt" ya da '
				+ `"${RESET_LABEL}" sınırsıza (0) döndürür.`,
		},
		{
			key: 'gpsLoss',
			badge: 'GPS',
			label: () => 'GPS kesik',
			description: 'SITL\'in GPS\'i kapalı, konum kaybolur. Kalıcıdır; "GPS\'i aç" ya da '
				+ `"${RESET_LABEL}" ile kapanır.`,
		},
		{
			key: 'gpsSpoofing',
			badge: 'GPS sahte',
			label: () => 'GPS sahteciliği',
			description: 'SITL\'in GPS\'i gerçek konumdan uzaklaşır: hız glitch\'iyle (SIM_GPS1_GLTV) yavaşça, '
				+ 'yaklaşık 4 m/s kuzeydoğuya ve 0,5 m/s yukarı; eski firmware\'de konum glitch\'iyle (SIM_GPS1_GLTCH, '
				+ 'SIM_GPS_GLITCH) bir anda yaklaşık 200 m ve 40 m. Barometre ve hava hızı doğru kalır, çekirdeğin GPS '
				+ 'sahteciliği tespiti denenir. Kalıcıdır; "Sahteciliği durdur" ya da '
				+ `"${RESET_LABEL}" ile kapanır.`,
		},
		{
			key: 'lowRtlAltitude',
			badge: 'Alçak irtifa',
			label: (f) => (f?.rtlAltitudeM != null && f.lowRtlAltitude
				? `Alçak eve dönüş irtifası ${Math.round(f.rtlAltitudeM)} m` : 'Alçak eve dönüş irtifası'),
			description: 'Eve dönüş irtifasını (RTL_ALTITUDE; eski firmware\'de ALT_HOLD_RTL) 20 m\'ye çeker ve İHA\'yı eve döndürür. Kalıcıdır; '
				+ '"Alçak dönüşü kapat" İHA\'nın kendi eve dönüş irtifasına (IHA-1 100 m, her İHA 30 m daha yüksek) döndürür (eve dönüş göndermez), '
				+ `"${RESET_LABEL}" de aynı değere döndürür.`,
		},
	];

	/** The fault that is not a parameter: the adapter stops publishing for a while (test page legend only). */
	const LINK_DROP_DESCRIPTION = 'Adaptör İHA\'nın telemetrisini seçilen süre yayınlamaz (bağlantı kaybı). '
		+ 'Geçicidir: süre dolunca kendiliğinden biter, düğmeye yeniden basınca erken biter. Geri sayım komutun '
		+ 'kabul zamanından hesaplanır (SITL parametresi değildir).';

	/**
	 * The on/off buttons of the test page, one per fault and drone. offText / onText: the button while the fault
	 * is off / on; on / off: the command that turns it on / off; offHint / onHint: the tooltip.
	 */
	const TOGGLES = [
		{
			key: 'batteryDrain',
			offText: 'Bataryayı boşalt',
			onText: 'Boşaltmayı durdur',
			on: { type: 'FAULT_BATTERY_DRAIN' },
			off: { type: 'FAULT_BATTERY_DRAIN_OFF' },
			offHint: 'Akım ölçeği 68 olur (BATT_AMP_PERVLT), batarya yüzdesi 4 kat hızlı düşer',
			onHint: 'Akım ölçeği 17\'ye döner (BATT_AMP_PERVLT); batarya doldurulmaz',
		},
		{
			key: 'gpsLoss',
			offText: 'GPS kes',
			onText: 'GPS\'i aç',
			on: { type: 'FAULT_GPS_LOSS', params: { enabled: true } },
			off: { type: 'FAULT_GPS_LOSS', params: { enabled: false } },
			offHint: 'SITL\'in GPS\'i kapanır, konum kaybolur',
			onHint: 'SITL\'in GPS\'i yeniden açılır',
		},
		{
			key: 'gpsSpoofing',
			offText: 'GPS sahteciliği',
			onText: 'Sahteciliği durdur',
			on: { type: 'FAULT_GPS_SPOOF', params: { enabled: true } },
			off: { type: 'FAULT_GPS_SPOOF', params: { enabled: false } },
			offHint: 'SITL\'in GPS konumu yavaşça kaydırılır (SIM_GPS1_GLTV; eski firmware\'de bir anda kayar)',
			onHint: 'GPS kaydırması sıfırlanır, konum gerçeğe döner',
		},
		{
			key: 'lowRtlAltitude',
			offText: 'Alçak eve dönüş',
			onText: 'Alçak dönüşü kapat',
			on: { type: 'FAULT_LOW_ALTITUDE' },
			off: { type: 'FAULT_LOW_ALTITUDE_OFF' },
			offHint: 'Eve dönüş irtifası 20 m olur (RTL_ALTITUDE) ve İHA eve döner (RTL)',
			onHint: 'Eve dönüş irtifası İHA\'nın kendi değerine döner (RTL_ALTITUDE: IHA-1 100 m, her İHA 30 m daha yüksek); eve dönüş gönderilmez',
		},
	];

	const LINK_DROP = {
		offText: 'Bağlantıyı kes',
		onText: 'Bağlantı kesik',
		off: { type: 'FAULT_LINK_DROP_OFF' },
		onHint: 'Tıklayınca bağlantı kesme erken biter',
	};

	/** The capacity fault has no button: a warning and a "düzelt" link while SIM_BATT_CAP_AH is limited. */
	const CAPACITY_FIX = { type: 'FAULT_BATTERY_CAPACITY_OFF' };

	/** The command types whose ACCEPTED ends a link drop on the adapter. */
	const LINK_DROP_ENDS = ['FAULT_LINK_DROP_OFF', 'FAULT_RESET'];

	const STATE_TEXTS = { true: 'Açık', false: 'Kapalı', null: 'Bilinmiyor' };

	/** "4", "0,3": at most 2 decimals, Turkish decimal comma. */
	function formatFactor(value) {
		return String(Math.round(value * 100) / 100).replace('.', ',');
	}

	/**
	 * One row per fault for a drone: { key, label, on (true, false or null when unknown), state ("Açık", "Kapalı",
	 * "Bilinmiyor"), description }.
	 */
	function rows(simFaults) {
		return FAULTS.map((fault) => {
			const value = simFaults?.[fault.key];
			const on = value == null ? null : Boolean(value);
			return { key: fault.key, label: fault.label(simFaults), on, state: STATE_TEXTS[on], description: fault.description };
		});
	}

	/** The faults that are on, in FAULTS order. */
	function active(simFaults) {
		return FAULTS.filter((fault) => simFaults?.[fault.key] === true);
	}

	/**
	 * The badge of the card and the list row: "SİM ARIZASI: BOŞALTMA", with "+N" for more faults; null when none is
	 * on (nothing is shown). upper: the Turkish upper-case function (ui.js Ui.upper).
	 */
	function badgeText(simFaults, upper) {
		const on = active(simFaults);
		if (on.length === 0) {
			return null;
		}
		const more = on.length > 1 ? ` +${on.length - 1}` : '';
		return upper(`Sim arızası: ${on[0].badge}${more}`);
	}

	/** The badge's tooltip: every fault that is on with its value, and that it lasts until it is turned off. */
	function badgeTitle(simFaults) {
		const on = active(simFaults);
		if (on.length === 0) {
			return '';
		}
		return `Simülasyonda açık arıza: ${on.map((fault) => fault.label(simFaults)).join(', ')}. `
			+ `Kapatılana kadar sürer (SITL yeniden başlasa da); test sayfasında arızanın düğmesi ya da "${RESET_LABEL}".`;
	}

	// --- On/off buttons (test page) -----------------------------------------------------------

	/**
	 * How a toggle's button looks: { on, text, disabled, title, action, sending }.
	 * on: the fault is on by simFaults (the button is lit, --warn); text: not upper-cased; action: the command a
	 * click sends ({ type, params }), null while disabled.
	 * ctx: { link (linkStatus), pending (a command of this button is on its way, see settled) }.
	 */
	function toggleView(toggle, simFaults, ctx = {}) {
		const value = simFaults?.[toggle.key];
		const on = value === true;
		const view = { on, text: on ? toggle.onText : toggle.offText, disabled: true, action: null, sending: false };
		if (ctx.pending) {
			return { ...view, text: SENDING_TEXT, title: SENDING_TITLE, sending: true };
		}
		if (simFaults == null) {
			return { ...view, title: WAITING_TITLE };
		}
		if (value == null) {
			return { ...view, title: UNKNOWN_TITLE };
		}
		if (ctx.link !== 'ONLINE') {
			return { ...view, title: NOT_ONLINE_TITLE };
		}
		return { ...view, disabled: false, title: on ? toggle.onHint : toggle.offHint, action: on ? toggle.off : toggle.on };
	}

	/**
	 * Whether a toggle's command no longer holds its button: it did not go through (final but not ACCEPTED), or it
	 * was ACCEPTED and simFaults shows the state it asked for, or SETTLE_MS passed since.
	 * pending: { want (true = turning on), status, acceptedAt (ms, when it was ACCEPTED) }.
	 */
	function settled(pending, simFaults, key, now) {
		if (pending.status == null || pending.status === 'PENDING') {
			return false;
		}
		if (pending.status !== 'ACCEPTED') {
			return true;
		}
		return simFaults?.[key] === pending.want || now - pending.acceptedAt >= SETTLE_MS;
	}

	/** Whole seconds left of a link drop that ends at `until` (ms), 0 when none is in effect. */
	function linkDropRemaining(until, now) {
		return until == null ? 0 : Math.max(0, Math.ceil((until - now) / 1000));
	}

	/**
	 * The link drop button: { on, text, countdown ("4 sn", or null), disabled, title, action, sending }.
	 * ctx: { until (ms, end of the drop in effect, or null), now, link, pending, seconds (of the select) }.
	 * While the drop is on, the drone goes STALE and LOST; ending it early still works (the core takes
	 * FAULT_LINK_DROP_OFF whatever the link).
	 */
	function linkDropView(simFaults, ctx) {
		const remaining = linkDropRemaining(ctx.until, ctx.now);
		const on = remaining > 0;
		const view = { on, text: on ? LINK_DROP.onText : LINK_DROP.offText, countdown: on ? `${remaining} sn` : null,
			disabled: true, action: null, sending: false };
		if (ctx.pending) {
			return { ...view, text: SENDING_TEXT, countdown: null, title: SENDING_TITLE, sending: true };
		}
		if (on) {
			return { ...view, disabled: false, title: LINK_DROP.onHint, action: LINK_DROP.off };
		}
		if (simFaults == null) {
			return { ...view, title: WAITING_TITLE };
		}
		if (ctx.link !== 'ONLINE') {
			return { ...view, title: NOT_ONLINE_TITLE };
		}
		return { ...view, disabled: false, title: `Adaptör telemetriyi ${ctx.seconds} sn yayınlamaz`,
			action: { type: 'FAULT_LINK_DROP', params: { seconds: ctx.seconds } } };
	}

	/**
	 * When the link drop of a drone ends (ms), from its commands (CommandDto, any order): the last ACCEPTED
	 * FAULT_LINK_DROP, unless a FAULT_LINK_DROP_OFF or FAULT_RESET was ACCEPTED after it; null when none.
	 * The end is completedAt + seconds: the adapter starts the drop when it accepts the command.
	 */
	function linkDropUntil(commands) {
		const accepted = (commands ?? [])
			.filter((c) => c.status === 'ACCEPTED' && c.completedAt != null
				&& (c.type === 'FAULT_LINK_DROP' || LINK_DROP_ENDS.includes(c.type)))
			.sort((a, b) => Date.parse(a.completedAt) - Date.parse(b.completedAt));
		const last = accepted.at(-1);
		if (last?.type !== 'FAULT_LINK_DROP' || last.params?.seconds == null) {
			return null;
		}
		return Date.parse(last.completedAt) + last.params.seconds * 1000;
	}

	/**
	 * The warning of a limited simulated pack: { text, title, action } while simFaults says so, else null.
	 * ctx: { link, pending }; action is null (the link disabled) while not ONLINE or on its way.
	 */
	function capacityWarning(simFaults, ctx = {}) {
		if (simFaults?.batteryCapacityLimited !== true) {
			return null;
		}
		const fault = FAULTS.find((f) => f.key === 'batteryCapacityLimited');
		const text = fault.label(simFaults);
		if (ctx.pending) {
			return { text, title: SENDING_TITLE, action: null, sending: true };
		}
		if (ctx.link !== 'ONLINE') {
			return { text, title: NOT_ONLINE_TITLE, action: null, sending: false };
		}
		return { text, title: 'SIM_BATT_CAP_AH 0\'a (sınırsız) döner; diğer arızalara ve şarja dokunulmaz',
			action: CAPACITY_FIX, sending: false };
	}

	const api = {
		FAULTS, TOGGLES, LINK_DROP, CAPACITY_FIX, RESET_LABEL, LINK_DROP_DESCRIPTION, SENDING_TEXT, WAITING_TITLE,
		NOT_ONLINE_TITLE, SETTLE_MS, rows, active, badgeText, badgeTitle, formatFactor, toggleView, settled,
		linkDropRemaining, linkDropView, linkDropUntil, capacityWarning,
	};
	root.OtonomSimFaults = api;
})(typeof window !== 'undefined' ? window : globalThis);
