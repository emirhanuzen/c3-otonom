'use strict';

/*
 * The texts of the ESTIMATED impact point of a drone that cannot make it home (the core's
 * returnBattery.impactPoint: lat, lon, radiusM, insideZone, zoneName, distanceM, secondsToImpact), drawn by
 * map.js only while the core sends one. No DOM, so it can be tested on its own
 * (src/test/resources/js/impact-logic.test.js, run by ImpactLogicJsTest). Exposed as window.OtonomImpact
 * (globalThis.OtonomImpact outside a browser).
 *
 * It is only an estimate (straight line home, the current consumption and speed, a glide after the battery is
 * spent): every text says "tahmini", and nothing is done with it automatically.
 */
(function (root) {
	/** The time is shown to the nearest this many seconds: it is an estimate, and a ticking second would flicker. */
	const TIME_STEP_S = 5;

	/** The impact point to draw, or null: only when the drone cannot make it home and the core sent a point. */
	function impactOf(state) {
		const need = state?.returnBattery;
		const point = need?.impactPoint;
		return need?.unreachable && point && Number.isFinite(point.lat) && Number.isFinite(point.lon) ? point : null;
	}

	/** "1.234" -> "1,2 km", "850 m". */
	function formatDistance(metres) {
		return metres < 1000 ? `${Math.round(metres)} m` : `${(Math.round(metres / 100) / 10).toFixed(1).replace('.', ',')} km`;
	}

	/** "yaklaşık 2 dk 10 sn sonra", "yaklaşık 45 sn sonra", to the nearest TIME_STEP_S. */
	function formatTime(seconds) {
		const total = Math.max(0, Math.round(seconds / TIME_STEP_S) * TIME_STEP_S);
		const minutes = Math.floor(total / 60);
		const rest = total % 60;
		const text = minutes === 0 ? `${rest} sn` : (rest === 0 ? `${minutes} dk` : `${minutes} dk ${rest} sn`);
		return `yaklaşık ${text} sonra`;
	}

	/** The map label of every drone's point: "Tahmini düşme ±300 m". */
	function label(point) {
		return `Tahmini düşme ±${Math.round(point.radiusM)} m`;
	}

	/**
	 * The selected drone's label: the radius, then the distance and the time, and the no-fly zone when the point
	 * lies in one, each on its own line.
	 */
	function detailLines(point) {
		const lines = [label(point), `${formatDistance(point.distanceM)} ileride, ${formatTime(point.secondsToImpact)}`];
		if (point.insideZone && point.zoneName) {
			lines.push(`Yasak bölgede: ${point.zoneName}`);
		}
		return lines;
	}

	/** The tooltip (title) of the point: what it is and that it is only an estimate. */
	function title(point) {
		return `Tahmini düşme noktası (yalnız tahmin): eve giden düz çizgide, kalan bataryanın götüreceği yer artı `
			+ `motor durduktan sonraki süzülme. ${formatDistance(point.distanceM)} ileride, `
			+ `${formatTime(point.secondsToImpact)}; belirsizlik ±${Math.round(point.radiusM)} m.`
			+ (point.insideZone && point.zoneName ? ` Tahmini nokta yasak bölgede: ${point.zoneName}.` : '')
			+ ' Otomatik eylem yok.';
	}

	/** Gap (px) between the X and its label; Leaflet tooltip offset per side. */
	const LABEL_GAP_PX = 10;
	const LABEL_SIDES = ['right', 'left', 'top', 'bottom'];

	/** Where the label of a point at (x, y) of size { width, height } lands on a side, in the same pixel frame. */
	function labelRect(side, x, y, size) {
		const { width: w, height: h } = size;
		switch (side) {
			case 'left':
				return { left: x - LABEL_GAP_PX - w, top: y - h / 2, right: x - LABEL_GAP_PX, bottom: y + h / 2 };
			case 'top':
				return { left: x - w / 2, top: y - LABEL_GAP_PX - h, right: x + w / 2, bottom: y - LABEL_GAP_PX };
			case 'bottom':
				return { left: x - w / 2, top: y + LABEL_GAP_PX, right: x + w / 2, bottom: y + LABEL_GAP_PX + h };
			default:
				return { left: x + LABEL_GAP_PX, top: y - h / 2, right: x + LABEL_GAP_PX + w, bottom: y + h / 2 };
		}
	}

	function overlaps(a, b) {
		return a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom;
	}

	/** Leaflet's tooltip offset [x, y] for a side. */
	function labelOffset(side) {
		return { right: [LABEL_GAP_PX, 0], left: [-LABEL_GAP_PX, 0], top: [0, -LABEL_GAP_PX],
			bottom: [0, LABEL_GAP_PX] }[side];
	}

	/**
	 * Where the label of the X at (x, y) goes so that it overlaps none of the obstacles (the selected drone's
	 * card), each { left, top, right, bottom } in the map's pixels: { side, offset } for Leaflet's tooltip. The
	 * first free side of right, left, top, bottom; right when nothing is in the way. When no side is free (the X
	 * itself is under the card) the label goes straight above the X, lifted clear of the card's top edge, so it
	 * still sits on the dashed line from the drone.
	 */
	function labelPlacement(x, y, size, obstacles) {
		const side = LABEL_SIDES.find((s) => !obstacles.some((rect) => overlaps(labelRect(s, x, y, size), rect)));
		if (side) {
			return { side, offset: labelOffset(side) };
		}
		const lifts = obstacles.filter((rect) => overlaps(labelRect('top', x, y, size), rect))
			.map((rect) => rect.top - y - LABEL_GAP_PX);
		return { side: 'top', offset: [0, Math.min(-LABEL_GAP_PX, ...lifts)] };
	}

	const api = { impactOf, formatDistance, formatTime, label, detailLines, title, labelPlacement, labelOffset };
	root.OtonomImpact = api;
})(typeof window !== 'undefined' ? window : globalThis);
