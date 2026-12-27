'use strict';

/*
 * The 3D view (docs/design/3d-gorunum.md, sections 4-6; stages 3 and 4), used by map.js through
 * window.OtonomView3d.attach(hooks). It takes the 2D map's place and shows the same drones from the same source, live or a
 * replay: the aircraft (model, map symbol or point by distance), a line down to the ground, the trail, the planned route,
 * the home with the RTL altitude, the no-fly zones as volumes, and, only while there is one, a collision warning with its
 * protection cylinders and the estimated impact point. The arithmetic is in scene-logic.js.
 *
 * A click on the ground picks a GOTO target or adds a mission waypoint, as on the 2D map; map.js asks for it and does the
 * rest. Without terrain data that is off. Zones are drawn and missions are otherwise edited in 2D.
 *
 * - CesiumJS is not part of the page: it is loaded when 3D is opened for the first time.
 * - Terrain and imagery: Cesium ion with the token of GET /api/ui/config, else flat ground with OpenStreetMap, else the
 *   coarse images that come with Cesium. Cesium's own built-in token is never used. The token is never logged, and
 *   neither are ion's errors, whose texts can hold a URL with it.
 * - Everything is drawn with primitives on request: a frame is rendered only while a drone or the camera moves.
 * - Labels are HTML over the canvas with the 2D map's styles, so they look the same and follow the theme.
 * - Back in 2D the drawing stops; after HIDDEN_TTL_MS the whole scene is destroyed and built anew the next time.
 *
 * Keys: V 2D / 3D, C the next camera, Esc leaves the chase camera.
 */
window.OtonomView3d = (() => {
	const Logic = window.OtonomSceneLogic;
	const MissionLogic = window.OtonomMissionLogic;
	const Ui = window.OtonomUi;
	const Layout = window.OtonomLayout;

	const CESIUM_URL = 'https://cdn.jsdelivr.net/npm/cesium@1.148.1/Build/Cesium/';
	const CESIUM_FILES = {
		script: ['Cesium.js', 'sha384-NjnfFmgGsZtIySUfjWCAj8vyIDsmBcVTfQir26MMRe9pYb7nAJQbnclZdJ0QaMSp'],
		style: ['Widgets/widgets.css', 'sha384-ghEeMdcWWzRv/BPeUcX835vcKDGrxvROXisl/Btpv3GeekBUXTSPVcFJpI1Tcrgp'],
	};
	const OSM_URL = 'https://tile.openstreetmap.org/';
	/** Its licence wants this on the map, not behind a link. */
	const OSM_CREDIT = '© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> '
		+ 'katkıda bulunanlar';
	const SOURCE_TIMEOUT_MS = 10_000;
	const HIDDEN_TTL_MS = 10 * 60 * 1000;
	/** Distances, line of sight, ground heights, trails and labels are looked after this often; positions every frame. */
	const SLOW_MS = 200;
	const GROUND_RETRY_MS = 5000;
	const TOAST_MS = 10_000;

	/** The model is an airliner of 25.7 m span; the drones have about 3 m. */
	const MODEL_URL = 'models/ucak.glb';
	const MODEL_SCALE = 3 / 25.7;
	const MODEL_MIN_PX = 48;
	/** The model's bounding radius and the depth of its belly below its origin, in its own metres. */
	const MODEL_RADIUS = 17.2;
	const MODEL_BELLY = 2.3;
	const TRAIL_OPACITY = 0.85;
	const TRAIL_WIDTH = 3;
	const ENTER_PITCH = -50;
	const FOCUS_PITCH = -35;
	const FOCUS_RANGE_M = 1500;
	const TERRAIN_COLOR_KEY = 'otonom.terrainColor';
	/** DESIGN.md 6: the active leg solid, the coming ones dashed, the flown ones faded. */
	const LEG_STYLES = {
		active: { width: 2.5, opacity: 0.95 },
		next: { width: 1.5, opacity: 0.8, dash: true },
		done: { width: 1.5, opacity: 0.3 },
		goto: { width: 1.5, opacity: 0.7 },
		/** A GOTO waiting for its confirmation, and the mission in the editor (its colors: missions.js drawLeg). */
		preview: { width: 3, opacity: 0.9, dash: true },
		pending: { width: 2, opacity: 0.8, dash: true, tone: '--text-3' },
		blocked: { width: 3.5, opacity: 0.9, tone: '--crit' },
		clear: { width: 3, opacity: 0.9, dash: true, tone: '--accent' },
	};
	const ZONE_TONES = { PERMANENT: '--zone-perm', TEMPORARY: '--zone-temp', MISSION: '--zone-mission' };
	const ZONE_FILL = 0.18;
	const ZONE_PASSIVE_FILL = 0.06;
	/** The ground under a zone's edges is asked for this often, or less often on a long one. */
	const ZONE_STEP_M = 150;
	const ZONE_MAX_POINTS = 400;
	/** Up to this many corners get an upright edge. */
	const ZONE_MAX_UPRIGHTS = 40;
	/** Lines on the ground are drawn this much above it, so the coarser drawn terrain does not hide them. */
	const GROUND_LIFT_M = 3;
	const RTL_OPACITY = 0.4;
	/** Marks from this rank on are warnings: their texts are never left out (placeSceneMarks). */
	const WARNING_RANK = 4;
	const IMPACT_ICON = '<svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true"><path d="M3 3 L13 13 M13 3 L3 13"/></svg>';
	const APPROACH_ICON = '<svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">'
		+ '<path d="M8 1.5 L14.5 8 L8 14.5 L1.5 8 Z"/></svg>';
	const CAMERAS = ['free', 'follow', 'top'];
	const DASH_PX = 14;
	const CONTOUR_OPACITY = 0.75;
	/**
	 * A line with a dark contour on both sides, and a fainter one in the gaps when it is dashed (dashLength 0: solid). Cesium's own line
	 * materials have either an outline or dashes. The contour fades with the line's color. The declaration of
	 * v_polylineAngle has to stay as it is: Cesium looks for it in the text.
	 */
	const CONTOUR_MATERIAL = 'OtonomContourLine';
	const CONTOUR_SOURCE = `
		in float v_width;
		in float v_polylineAngle;
		czm_material czm_getMaterial(czm_materialInput materialInput) {
			czm_material material = czm_getDefaultMaterial(materialInput);
			float fromEdge = (0.5 - abs(materialInput.st.t - 0.5)) * v_width;
			float along = cos(v_polylineAngle) * gl_FragCoord.x - sin(v_polylineAngle) * gl_FragCoord.y;
			bool gap = dashLength > 0.0 && fract(along / (dashLength * czm_pixelRatio)) >= 0.6;
			float inside = gap ? 0.0 : smoothstep(contourPx - 0.5, contourPx + 0.5, fromEdge);
			vec4 shown = czm_gammaCorrect(mix(vec4(contourColor.rgb, contourColor.a * color.a * (gap ? 0.45 : 1.0)), color, inside));
			material.emission = shown.rgb;
			material.alpha = shown.a;
			return material;
		}`;

	const NO_GPU = '3D kullanılamıyor: tarayıcıda donanım hızlandırma kapalı (Edge → Ayarlar → Sistem → '
		+ 'Grafik hızlandırmayı kullan)';
	const NO_WEBGL = '3D kullanılamıyor: tarayıcı WebGL2 desteklemiyor';

	/**
	 * Why this browser cannot draw 3D, or null, and its GPU's name. Drawing in software is refused, except with
	 * ?gl=software for headless checks.
	 */
	function probeGpu() {
		const software = new URLSearchParams(location.search).get('gl') === 'software';
		const context = (strict) => document.createElement('canvas')
			.getContext('webgl2', { failIfMajorPerformanceCaveat: strict });
		const gl = context(!software);
		const name = (g) => {
			const info = g.getExtension('WEBGL_debug_renderer_info');
			return info ? String(g.getParameter(info.UNMASKED_RENDERER_WEBGL)) : null;
		};
		const answer = gl ? { reason: null, gpu: name(gl) }
			: { reason: software || !context(false) ? NO_WEBGL : NO_GPU, gpu: null };
		gl?.getExtension('WEBGL_lose_context')?.loseContext();
		return answer;
	}

	let cesiumLoading = null;

	/** Loads CesiumJS once; a failed load may be tried again. */
	function loadCesium() {
		cesiumLoading ??= new Promise((resolve, reject) => {
			window.CESIUM_BASE_URL = CESIUM_URL;
			const add = (element, attribute, [file, integrity]) => {
				element.integrity = integrity;
				element.crossOrigin = 'anonymous';
				element[attribute] = CESIUM_URL + file;
				document.head.append(element);
				return element;
			};
			const style = document.createElement('link');
			style.rel = 'stylesheet';
			add(style, 'href', CESIUM_FILES.style);
			const script = add(document.createElement('script'), 'src', CESIUM_FILES.script);
			script.addEventListener('load', () => resolve(window.Cesium));
			script.addEventListener('error', () => {
				script.remove();
				style.remove();
				cesiumLoading = null;
				reject(new Error('CesiumJS yüklenemedi (internet bağlantısını denetleyin)'));
			});
		});
		return cesiumLoading;
	}

	function withTimeout(promise) {
		let timer;
		return Promise.race([promise, new Promise((_, reject) => {
			timer = setTimeout(() => reject(new Error('timeout')), SOURCE_TIMEOUT_MS);
		})]).finally(() => clearTimeout(timer));
	}

	/**
	 * hooks.entries(): [{ state, home, rtlAltitudeM, impact, ... }] of the drones on the map (map.js): home { lat, lon,
	 * altMsl } or null, impact { lat, lon, radiusM, lines } or null; a live one with segments, the trail's { latLng, altRel,
	 * time }; a replayed one (state.replay) with pieces of [lat, lon, altRel], pieceKey, and start { lat, lon }.
	 * hooks.routes(): the planned routes, [{ id, key, droneId, points: [{ lat, lon, alt }], legs: [{ from, to, kind }], frame,
	 * numbered }]; key changes with the content, numbered: the waypoints get their numbers while the drone is selected, or
	 * 'always'. droneId null: of no drone, tone then names its color.
	 * hooks.trail(): { visible, durationMs }.
	 * hooks.conflicts(): the drawn collision warnings, [{ alarmId, droneId, peerDroneId, severity, stale, label, approach }],
	 * approach { cpa1, cpa2, label } or null. hooks.zones(): { version, zones } of geofences.js shown().
	 * hooks.fences(): { key, polygons (GeoJSON) } of the shown autopilot limits, or null.
	 * hooks.targets(): the GOTO targets, [{ key, droneId, lat, lon }].
	 * hooks.wantsGround(): the next click picks a place on the ground; hooks.onGround({ lat, lon }): the picked one.
	 * hooks.droneColor(id), droneLabel(id), markerText(state), ageText(state), isStale(state), hasCritical(id).
	 * hooks.symbol(state): the 2D symbol as { key, url, width, height, offsetX, offsetY, turns } (turns: with the heading).
	 * hooks.selectedId(), hooks.select(id).
	 * hooks.mapView(): { lat, lon, zoom } of the 2D map; hooks.setMapView(view).
	 * hooks.block(): why 3D cannot be opened now, or null. hooks.onChange(open): the view changed.
	 * After the drones on the map became others (a replay opened or closed) map.js calls sourceChanged().
	 * hooks.toast(kind, title, status, detail, ms).
	 */
	function attach(hooks) {
		const rootEl = document.querySelector('#map3d');
		const canvasEl = rootEl.querySelector('.view3d-canvas');
		const marksEl = rootEl.querySelector('.view3d-marks');
		const creditsEl = rootEl.querySelector('.view3d-credits');
		const terrainNoteEl = rootEl.querySelector('.view3d-terrain-note');
		const homeNoteEl = rootEl.querySelector('.view3d-home-note');
		const zoneNoteEl = rootEl.querySelector('.view3d-zone-note');
		const viewButtons = [...document.querySelectorAll('[data-view]')];
		const button3dEl = document.querySelector('[data-view="3d"]');
		const cameraSwitchEl = document.querySelector('.camera-switch');
		const cameraButtons = [...document.querySelectorAll('[data-camera]')];
		const lowQualityEl = document.querySelector('.view3d-low-quality');
		const guardsEl = document.querySelector('.view3d-guards');
		const terrainColorButtons = [...document.querySelectorAll('[data-terrain-color]')];
		const infoEl = document.querySelector('.view3d-info');

		const { reason: gpuProblem, gpu } = probeGpu();
		let open = false;
		/** Grows with every opening and closing; what an earlier one still waits for is dropped. */
		let generation = 0;
		let loading = false;
		let Cesium = null;
		let config = null;
		/** The Cesium scene with everything on it, or null (see build()). */
		let world = null;
		let destroyTimer = null;
		let cameraMode = 'free';
		let lowQuality = false;
		/** The low quality is switched on by itself once; the operator may switch it off again. */
		let qualityWarned = false;
		/** "natural" or "muted" (Logic.imageryLook); kept in localStorage. */
		let terrainColor = readTerrainColor();

		// --- Opening and closing -------------------------------------------------------------------------

		const blockReason = () => gpuProblem ?? hooks.block();

		function toggle() {
			if (open || loading) {
				close();
			} else {
				show();
			}
		}

		async function show() {
			const reason = blockReason();
			if (reason !== null) {
				hooks.toast('failed', '3D görünüm', 'Açılamadı', reason, TOAST_MS);
				return;
			}
			if (open || loading) {
				return;
			}
			const mine = ++generation;
			loading = true;
			renderControls();
			try {
				if (!world) {
					Cesium = await loadCesium();
					config = await loadConfig();
					if (mine !== generation) {
						return;
					}
					const built = await build();
					if (mine !== generation) {
						built.viewer.destroy();
						return;
					}
					world = built;
				}
				await placeCamera(mine);
				if (mine !== generation) {
					return;
				}
			} catch (error) {
				if (mine === generation) {
					loading = false;
					destroy();
					renderControls();
					hooks.toast('failed', '3D görünüm', 'Açılamadı', error.message, TOAST_MS);
				}
				return;
			}
			clearTimeout(destroyTimer);
			loading = false;
			open = true;
			world.frames = [];
			world.lastRenderAt = null;
			world.slowAt = -Infinity;
			world.dirty = true;
			hooks.entries().forEach(({ state }) => push(state));
			world.viewer.useDefaultRenderLoop = true;
			document.body.classList.add('view-3d');
			renderControls();
			hooks.onChange(true);
		}

		/** Back to the 2D map, which goes to what the 3D camera looked at. */
		function close() {
			generation++;
			loading = false;
			if (open) {
				open = false;
				world.viewer.camera.cancelFlight();
				const view = currentView();
				world.leftCamera = { view, position: Cesium.Cartesian3.clone(world.viewer.camera.positionWC),
					direction: Cesium.Cartesian3.clone(world.viewer.camera.directionWC),
					up: Cesium.Cartesian3.clone(world.viewer.camera.upWC) };
				world.viewer.useDefaultRenderLoop = false;
				document.body.classList.remove('view-3d');
				hooks.setMapView(view);
				destroyTimer = setTimeout(destroy, HIDDEN_TTL_MS);
				hooks.onChange(false);
			}
			renderControls();
		}

		function destroy() {
			clearTimeout(destroyTimer);
			if (world) {
				const { viewer } = world;
				world = null;
				cameraMode = 'free';
				marksEl.replaceChildren();
				viewer.destroy();
				creditsEl.replaceChildren();
			}
		}

		/** Settings that cannot be read do not keep 3D closed: it opens as without a token, and says why. */
		async function loadConfig() {
			try {
				const response = await window.OtonomAuth.fetch('/api/ui/config');
				if (response.ok) {
					return await response.json();
				}
			} catch {
				// Below.
			}
			return { cesiumIonToken: null, modelMaxDistanceM: 3000, iconMaxDistanceM: 30000, failed: true };
		}

		// --- The scene -------------------------------------------------------------------------------------

		async function build() {
			// Never Cesium's built-in token: without ours there is none, and ion is not asked at all (sourcePlan).
			Cesium.Ion.defaultAccessToken = config.cesiumIonToken ?? '';
			const [terrain, imagery] = await Promise.all([chooseTerrain(), chooseImagery()]);
			creditsEl.replaceChildren();
			if (terrain.kind !== 'ION' && imagery.kind !== 'ION') {
				// Cesium's default is ion's logo, and nothing here comes from ion.
				Cesium.CreditDisplay.cesiumCredit = new Cesium.Credit('CesiumJS', true);
			}
			const viewer = new Cesium.Viewer(canvasEl, {
				animation: false, timeline: false, baseLayerPicker: false, geocoder: false, homeButton: false,
				sceneModePicker: false, navigationHelpButton: false, infoBox: false, selectionIndicator: false,
				fullscreenButton: false, projectionPicker: false, vrButton: false,
				scene3DOnly: true, skyBox: false, skyAtmosphere: false, shadows: false,
				baseLayer: imagery.layer, terrainProvider: terrain.provider,
				requestRenderMode: true, maximumRenderTimeChange: Infinity, useDefaultRenderLoop: false,
				showRenderLoopErrors: false, creditContainer: creditsEl, creditViewport: rootEl,
			});
			const { scene } = viewer;
			viewer.screenSpaceEventHandler.removeInputAction(Cesium.ScreenSpaceEventType.LEFT_DOUBLE_CLICK);
			viewer.screenSpaceEventHandler.setInputAction(({ position }) => pick(position),
				Cesium.ScreenSpaceEventType.LEFT_CLICK);
			scene.globe.depthTestAgainstTerrain = true;
			scene.globe.enableLighting = false;
			scene.globe.showGroundAtmosphere = false;
			scene.fog.enabled = false;
			scene.screenSpaceCameraController.minimumZoomDistance = 20;
			const add = (collection) => scene.primitives.add(collection);
			const built = {
				viewer, scene, terrain, imagery,
				lines: add(new Cesium.PolylineCollection()),
				trailLines: add(new Cesium.PolylineCollection()),
				routeLines: add(new Cesium.PolylineCollection()),
				billboards: add(new Cesium.BillboardCollection({ scene })),
				points: add(new Cesium.PointPrimitiveCollection()),
				/** droneId -> what is drawn of it (createDrone) */
				drones: new Map(),
				/** route id -> { droneId, key, lines, marks } */
				routes: new Map(),
				/** zone id -> { key, primitives, lines, label, place, note } (drawZone) */
				zones: new Map(),
				fence: null,
				/** alarmId -> { conflict, line, dash1, dash2 } of the collision warnings (updateConflicts) */
				conflicts: new Map(),
				/** key -> { el, position, rank, round } of the HTML marks other than the drones' (mark) */
				marks: new Map(),
				markRound: 0,
				/** "lat|lon" -> { height, retryAt } of the ground, null while asked for */
				grounds: new Map(),
				follow: null, followSet: null, flying: false,
				frames: [], lastRenderAt: null, rendered: false, slowAt: -Infinity, dirty: true, seenCamera: null, leftCamera: null,
				theme: null,
			};
			scene.preUpdate.addEventListener(() => tick(built));
			scene.postRender.addEventListener(() => {
				measureFrame(built);
				placeMarks(built);
			});
			scene.renderError.addEventListener(() => {
				console.error('3D çizim durdu');
				close();
				destroy();
				hooks.toast('failed', '3D görünüm', 'Kapandı', 'Çizim hatası oluştu; 3D yeniden açılabilir', TOAST_MS);
			});
			applyTheme(built);
			applyQuality(built);
			return built;
		}

		/** { provider, kind: 'ION' | 'FLAT', reason } */
		async function chooseTerrain() {
			let reason = config.failed ? 'NO_CONFIG' : 'NO_TOKEN';
			if (Logic.sourcePlan(config.cesiumIonToken).terrain.includes('ION')) {
				try {
					const provider = await withTimeout(Cesium.createWorldTerrainAsync());
					// The endpoint may answer while the tiles do not come: one real height proves both.
					const { lat, lon } = hooks.mapView();
					const [sample] = await withTimeout(Cesium.sampleTerrainMostDetailed(provider,
						[Cesium.Cartographic.fromDegrees(lon, lat)], true));
					if (Number.isFinite(sample.height)) {
						return { provider, kind: 'ION', reason: null };
					}
				} catch {
					// Not logged: the error's text can hold the token.
				}
				console.warn("Cesium ion arazisine ulaşılamadı; düz arazi kullanılıyor");
				reason = 'ION_FAILED';
			}
			return { provider: new Cesium.EllipsoidTerrainProvider(), kind: 'FLAT', reason };
		}

		/** { layer, kind: 'ION' | 'OSM' | 'NATURAL_EARTH' | null } */
		async function chooseImagery() {
			const makers = {
				ION: () => Cesium.createWorldImageryAsync(),
				OSM: async () => {
					await loadImage(`${OSM_URL}0/0/0.png`);
					return new Cesium.OpenStreetMapImageryProvider({ url: OSM_URL, maximumLevel: 19,
						credit: new Cesium.Credit(OSM_CREDIT, true) });
				},
				NATURAL_EARTH: () => Cesium.TileMapServiceImageryProvider
					.fromUrl(Cesium.buildModuleUrl('Assets/Textures/NaturalEarthII')),
			};
			for (const kind of Logic.sourcePlan(config.cesiumIonToken).imagery) {
				try {
					return { layer: new Cesium.ImageryLayer(await withTimeout(makers[kind]())), kind };
				} catch {
					console.warn(`3D görüntü kaynağı kullanılamıyor: ${kind}`);
				}
			}
			return { layer: false, kind: null };
		}

		function loadImage(url) {
			return new Promise((resolve, reject) => {
				const image = new Image();
				image.crossOrigin = 'anonymous';
				image.onload = resolve;
				image.onerror = () => reject(new Error('image'));
				image.src = url;
			});
		}

		const color = (css, alpha = 1) => Cesium.Color.fromCssColorString(css).withAlpha(alpha);
		const token = (name, alpha) => color(Ui.color(name), alpha);
		const solid = (c) => Cesium.Material.fromType('Color', { color: c });
		const dashed = (c) => Cesium.Material.fromType('PolylineDash', { color: c, gapColor: Cesium.Color.TRANSPARENT,
			dashLength: DASH_PX });

		/** { width, material } of a line over the terrain; over the natural picture with a contour, which widens it. */
		function stroke(c, width, isDashed = false) {
			const contourPx = Logic.lineContourPx(terrainColor);
			if (contourPx === 0) {
				return { width, material: (isDashed ? dashed : solid)(c) };
			}
			return { width: width + 2 * contourPx, material: new Cesium.Material({ fabric: { type: CONTOUR_MATERIAL,
				uniforms: { color: c, contourColor: token('--ink', CONTOUR_OPACITY), contourPx, dashLength: isDashed ? DASH_PX : 0 },
				source: CONTOUR_SOURCE } }) };
		}
		const at = (lat, lon, height) => Cesium.Cartesian3.fromDegrees(lon, lat, height);

		/** The colors of the theme and of the terrain color; what is drawn with them is drawn anew (stroke). */
		function applyTheme(w) {
			w.theme = window.OtonomTheme.get();
			w.scene.backgroundColor = token('--bg-0');
			w.scene.globe.baseColor = token('--bg-2');
			if (w.imagery.layer) {
				Object.assign(w.imagery.layer, Logic.imageryLook(terrainColor, w.theme));
			}
			w.routes.forEach((route) => removeRoute(w, route));
			w.routes.clear();
			w.zones.forEach((zone) => removeZone(w, zone));
			w.zones.clear();
			removeFence(w);
			w.conflicts.forEach((drawn) => removeConflict(w, drawn));
			w.conflicts.clear();
			w.drones.forEach((d) => {
				d.trailKey = null;
				d.homeMarkKey = null;
				d.rtlKey = null;
				d.guardKey = null;
				d.impactKey = null;
			});
			w.dirty = true;
		}

		function applyQuality(w) {
			w.scene.globe.maximumScreenSpaceError = lowQuality ? 4 : 2;
			w.viewer.resolutionScale = lowQuality ? 0.75 : 1;
			w.dirty = true;
		}

		// --- Ground heights ---------------------------------------------------------------------------------

		const groundKey = (lat, lon) => `${lat.toFixed(5)}|${lon.toFixed(5)}`;

		/**
		 * The ground's height at the points: known ones at once, the others asked from the terrain, together. null for one
		 * that is not known yet; it is asked again after GROUND_RETRY_MS when the terrain did not answer.
		 */
		function groundsAt(w, points) {
			if (w.terrain.kind === 'FLAT') {
				return points.map(() => 0);
			}
			const now = performance.now();
			const ask = [];
			const heights = points.map(({ lat, lon }) => {
				const key = groundKey(lat, lon);
				const known = w.grounds.get(key);
				if (!known || (known.height === null && now >= known.retryAt)) {
					w.grounds.set(key, { height: null, retryAt: Infinity });
					ask.push({ key, position: Cesium.Cartographic.fromDegrees(lon, lat) });
				}
				return known?.height ?? null;
			});
			if (ask.length > 0) {
				Cesium.sampleTerrainMostDetailed(w.terrain.provider, ask.map((a) => a.position)).catch(() => null).then(() => {
					ask.forEach(({ key, position }) => {
						// A failed tile leaves no height; the drawn terrain may still have one.
						const height = Number.isFinite(position.height) && position.height !== 0 ? position.height
							: w === world ? w.scene.globe.getHeight(position) : undefined;
						w.grounds.set(key, { height: height ?? null, retryAt: performance.now() + GROUND_RETRY_MS });
					});
					w.slowAt = -Infinity;
				});
			}
			return heights;
		}

		// --- Drones ------------------------------------------------------------------------------------------

		/**
		 * A state arrived: a live one, or a replay's at its playhead. That one is already interpolated and is drawn as it is,
		 * at once, so 2D and 3D show the same place; without a position there the drone is not in the scene.
		 */
		function push(state) {
			if (!open) {
				return;
			}
			const sample = Logic.sampleOf(state, performance.now());
			const known = world.drones.get(state.droneId);
			if (sample) {
				const d = known ?? createDrone(world, state.droneId);
				if (state.replay) {
					d.samples = [sample];
				} else {
					d.samples.push(sample);
				}
			} else if (state.replay && known) {
				removeDrone(world, known);
				world.drones.delete(state.droneId);
			}
		}

		function removeDrone(w, d) {
			[d.icon, d.home].forEach((billboard) => w.billboards.remove(billboard));
			[d.point, d.foot].forEach((point) => w.points.remove(point));
			w.lines.remove(d.line);
			[d.tail, ...d.trail].forEach((line) => w.trailLines.remove(line));
			removeRtl(w, d);
			removeGuards(w, d);
			removeImpact(w, d);
			if (d.model) {
				w.scene.primitives.remove(d.model);
			}
			d.el.remove();
			w.dirty = true;
		}

		/** The map shows other drones now (a replay opened or closed): nothing of the earlier ones stays. */
		function sourceChanged() {
			if (!world) {
				return;
			}
			const w = world;
			w.drones.forEach((d) => removeDrone(w, d));
			w.drones.clear();
			w.routes.forEach((route) => removeRoute(w, route));
			w.routes.clear();
			w.conflicts.forEach((drawn) => removeConflict(w, drawn));
			w.conflicts.clear();
			if (open) {
				hooks.entries().forEach(({ state }) => push(state));
			}
			w.slowAt = -Infinity;
			w.dirty = true;
		}

		function createDrone(w, droneId) {
			const id = { droneId };
			const line = (collection, width) => collection.add({ positions: [], width, show: false,
				material: solid(Cesium.Color.WHITE.clone()) });
			const el = document.createElement('div');
			el.className = 'drone-mark';
			el.hidden = true;
			el.innerHTML = '<div class="drone-leader" hidden></div><span class="drone-label"></span><span class="drone-age"></span>';
			const labelEl = el.querySelector('.drone-label');
			labelEl.addEventListener('click', () => hooks.select(droneId));
			// The label lies over the canvas; turning the wheel on it still zooms.
			labelEl.addEventListener('wheel', (event) => {
				event.preventDefault();
				w.viewer.canvas.dispatchEvent(new WheelEvent('wheel', event));
			}, { passive: false });
			marksEl.append(el);
			const d = {
				droneId, samples: [], drawn: null, position: new Cesium.Cartesian3(), height: null,
				/** Put in its place again though it did not move: the ground it is drawn from changed. */
				replace: false,
				/** Ground under the drone, for the altitude line. */
				ground: null, homeGround: null, homeGuessed: false, start: null,
				shown: null, occluded: false, distance: 0, state: null,
				model: null, modelReady: false,
				icon: w.billboards.add({ show: false, id, disableDepthTestDistance: Infinity }),
				point: w.points.add({ show: false, id, pixelSize: 8, disableDepthTestDistance: Infinity }),
				line: line(w.lines, 1),
				foot: w.points.add({ show: false, pixelSize: 7, color: Cesium.Color.TRANSPARENT.clone(), outlineWidth: 1.5,
					disableDepthTestDistance: 5000 }),
				home: w.billboards.add({ show: false, verticalOrigin: Cesium.VerticalOrigin.BOTTOM,
					disableDepthTestDistance: 5000 }),
				homeMarkKey: null,
				tail: line(w.trailLines, TRAIL_WIDTH),
				trail: [],
				trailKey: null, trailEnd: null,
				homeAltMsl: null, homePlace: null,
				rtl: [], rtlKey: null,
				/** The protection cylinders, [{ fill, edges }], moved with the drone. */
				guards: [], guardKey: null,
				/** { line, ring, end } to the estimated impact point */
				impact: null, impactKey: null,
				el, labelEl, ageEl: el.querySelector('.drone-age'), leaderEl: el.querySelector('.drone-leader'),
			};
			w.drones.set(droneId, d);
			loadModel(w, d, id);
			return d;
		}

		/** The glb is read once by the browser and shared by Cesium's resource cache. Without it the symbol stays. */
		async function loadModel(w, d, id) {
			try {
				const model = await Cesium.Model.fromGltfAsync({ url: MODEL_URL, id, scale: MODEL_SCALE,
					minimumPixelSize: MODEL_MIN_PX, show: false, scene: w.scene, environmentMapOptions: { enabled: false },
					silhouetteSize: 1, silhouetteColor: color(hooks.droneColor(d.droneId)) });
				if (w !== world || w.drones.get(d.droneId) !== d) {
					model.destroy();
					return;
				}
				d.model = w.scene.primitives.add(model);
				model.readyEvent.addEventListener(() => {
					d.modelReady = true;
					w.slowAt = -Infinity;
				});
			} catch (error) {
				console.error('Uçak modeli yüklenemedi:', error.message);
			}
		}

		/** Every animation frame, before Cesium decides whether to draw one. */
		function tick(w) {
			if (w !== world || !open) {
				return;
			}
			const now = performance.now();
			if (!w.rendered) {
				// Nothing moved at the last frame, so the time to the next drawn one is no frame time.
				w.lastRenderAt = null;
			}
			w.rendered = false;
			w.drones.forEach((d) => {
				if (moveDrone(w, d, now - Logic.DRAW_DELAY_MS)) {
					w.dirty = true;
				}
			});
			if (now - w.slowAt >= SLOW_MS) {
				w.slowAt = now;
				refresh(w);
			}
			if (w.dirty) {
				placeConflicts(w);
			}
			steerCamera(w);
			if (w.dirty) {
				w.dirty = false;
				w.scene.requestRender();
			}
		}

		/** Puts the drone where it was at the time; true when that is somewhere else than before. */
		function moveDrone(w, d, time) {
			const next = Logic.interpolate(d.samples, time);
			Logic.dropOld(d.samples, time);
			const height = next && Logic.droneHeight(d.homeGround, next.altRel);
			if (next === null || height === null) {
				return false;
			}
			const last = d.drawn;
			if (last && !d.replace && d.height === height && ['lat', 'lon', 'heading', 'pitch', 'roll'].every((k) => last[k] === next[k])) {
				return false;
			}
			d.replace = false;
			d.drawn = next;
			d.height = height;
			d.position = at(next.lat, next.lon, height);
			poseModel(w, d);
			d.icon.position = d.position;
			d.point.position = d.position;
			const foot = at(next.lat, next.lon, Math.min(d.ground ?? d.homeGround, height));
			d.line.positions = [d.position, foot];
			d.foot.position = foot;
			if (d.trailEnd) {
				d.tail.positions = [d.trailEnd, d.position];
			}
			if (d.impact) {
				d.impact.line.positions = [d.position, d.impact.end];
			}
			placeGuards(d);
			return true;
		}

		function metresPerPixel(w, distance) {
			return 2 * distance * Math.tan(w.scene.camera.frustum.fovy / 2) / w.viewer.canvas.clientHeight;
		}

		function poseModel(w, d) {
			if (!d.model || !d.drawn) {
				return;
			}
			const { heading, pitch, roll } = Logic.modelAngles(d.drawn.heading, d.drawn.pitch, d.drawn.roll);
			// The model is not to scale far away (MODEL_MIN_PX): one on the ground stands on it instead of being sunk in it.
			const distance = Cesium.Cartesian3.distance(w.scene.camera.positionWC, d.position);
			const scale = Math.max(MODEL_SCALE, MODEL_MIN_PX * metresPerPixel(w, distance) / (2 * MODEL_RADIUS));
			const lowest = (d.ground ?? d.homeGround) + MODEL_BELLY * scale;
			const position = d.height >= lowest ? d.position : at(d.drawn.lat, d.drawn.lon, lowest);
			d.model.modelMatrix = Cesium.Transforms.headingPitchRollToFixedFrame(position,
				new Cesium.HeadingPitchRoll(heading, pitch, roll));
		}

		/** What need not follow every frame: heights, distances, line of sight, looks, labels, trails, routes. */
		function refresh(w) {
			if (w.theme !== window.OtonomTheme.get()) {
				applyTheme(w);
			}
			const { camera } = w.scene;
			const cameraKey = `${camera.positionWC}`;
			const cameraMoved = cameraKey !== w.seenCamera;
			w.seenCamera = cameraKey;
			const trail = hooks.trail();
			const guessed = [];
			hooks.entries().forEach((entry) => {
				const d = w.drones.get(entry.state.droneId);
				if (!d) {
					return;
				}
				d.state = entry.state;
				updateHome(w, d, entry);
				if (d.homeGuessed) {
					guessed.push(hooks.droneLabel(d.droneId));
				}
				if (d.drawn) {
					updateGround(w, d);
					d.distance = Cesium.Cartesian3.distance(camera.positionWC, d.position);
					if (cameraMoved || w.dirty) {
						d.occluded = isOccluded(w, d);
						poseModel(w, d);
					}
					styleDrone(w, d);
					updateTrail(w, d, entry, trail);
					updateImpact(w, d, entry.impact);
				}
			});
			w.markRound++;
			updateConflicts(w, hooks.conflicts());
			updateZones(w);
			updateFence(w);
			markPlaces(w);
			sweepMarks(w);
			rootEl.classList.toggle('picking-target', hooks.wantsGround());
			homeNoteEl.hidden = guessed.length === 0;
			homeNoteEl.textContent = `Kalkış noktası bilinmiyor, yükseklik yaklaşık: ${guessed.join(', ')}`;
			updateRoutes(w);
			if (cameraMode === 'follow' && !followable()) {
				setCamera('free');
			}
			renderCameraButtons();
			checkSpeed(w);
		}

		/** The ground at the drone's home, where its altitudes start; at its first position while the home is unknown. */
		function updateHome(w, d, { home, start, rtlAltitudeM }) {
			const { position } = d.state;
			const known = home?.lat != null && home?.lon != null;
			d.homeGuessed = !known;
			d.start = start ?? d.start ?? (position?.lat == null ? null : { lat: position.lat, lon: position.lon });
			d.homePlace = known ? home : null;
			d.homeAltMsl = known ? home.altMsl ?? null : null;
			const place = known ? home : d.start;
			const [ground] = place ? groundsAt(w, [place]) : [null];
			// While a changed home is asked for, the drone stays at the old one's height.
			if (ground !== null && ground !== d.homeGround) {
				d.homeGround = ground;
				d.replace = true;
				d.trailKey = null;
			}
			const key = known && ground !== null ? `${groundKey(home.lat, home.lon)}|${ground}` : null;
			if (d.homeMarkKey !== key) {
				d.homeMarkKey = key;
				// Drones with the same home share one mark.
				const first = key !== null && ![...w.drones.values()].some((o) => o !== d && o.homeMarkKey === key && o.home.show);
				d.home.show = first;
				if (first) {
					d.home.position = at(home.lat, home.lon, ground);
					setImage(d.home, `home|${w.theme}`, homeImage);
				}
				w.dirty = true;
			}
			updateRtl(w, d, known && ground !== null ? { home, ground, altitude: rtlAltitudeM ?? null } : null);
		}

		const line3d = (w, positions, look) => w.lines.add({ positions, ...look });

		const closed = (points) => [...points, points[0]];

		function removeRtl(w, d) {
			d.rtl.forEach((line) => w.lines.remove(line));
			d.rtl = [];
		}

		/** The RTL altitude over the home: a faint line up to it and the circle flown there; nothing while it is unknown. */
		function updateRtl(w, d, rtl) {
			const radius = config.conflict?.loiterRadiusM ?? null;
			const drawn = rtl !== null && rtl.altitude !== null;
			const key = drawn ? [groundKey(rtl.home.lat, rtl.home.lon), rtl.ground, rtl.altitude, radius].join('|') : '';
			if (d.rtlKey === key) {
				return;
			}
			d.rtlKey = key;
			removeRtl(w, d);
			d.rtlTop = null;
			w.dirty = true;
			if (!drawn) {
				return;
			}
			const { home, ground, altitude } = rtl;
			const top = ground + altitude;
			const uav = color(hooks.droneColor(d.droneId), RTL_OPACITY);
			d.rtl.push(line3d(w, [at(home.lat, home.lon, ground), at(home.lat, home.lon, top)], stroke(uav, 1)));
			if (radius !== null) {
				const ring = Logic.circlePoints(home, radius).map((p) => at(p.lat, p.lon, top));
				d.rtl.push(line3d(w, closed(ring), stroke(uav, 1.5)));
			}
			d.rtlTop = { position: at(home.lat, home.lon, top), text: `RTL ${Math.round(altitude)} m`, key };
		}

		// --- Collision warning ------------------------------------------------------------------------------------

		function removeGuards(w, d) {
			d.guards.forEach(({ fill, edges }) => {
				if (fill) {
					w.scene.primitives.remove(fill);
				}
				w.scene.primitives.remove(edges);
			});
			d.guards = [];
		}

		/** The protection cylinders of the drones in a warned pair (of all with the option), and the pairs' lines. */
		function updateConflicts(w, conflicts) {
			const worst = new Map();
			conflicts.forEach(({ droneId, peerDroneId, severity, stale }) => [droneId, peerDroneId].forEach((id) => {
				const before = worst.get(id);
				worst.set(id, { severity: before?.severity === 'CRITICAL' ? 'CRITICAL' : severity, stale: stale && (before?.stale ?? true) });
			}));
			w.drones.forEach((d) => {
				const warned = worst.get(d.droneId) ?? null;
				const cylinders = d.drawn && d.state && (warned || !hooks.isStale(d.state))
					? Logic.protectionCylinders(warned?.severity ?? null, config.conflict, guardsEl.checked) : [];
				const key = JSON.stringify([cylinders, warned?.stale ?? false]);
				if (d.guardKey === key) {
					return;
				}
				d.guardKey = key;
				removeGuards(w, d);
				d.guards = cylinders.map((cylinder) => createGuard(w, cylinder, warned?.stale ? 0.5 : 1));
				placeGuards(d);
				w.dirty = true;
			});

			const wanted = new Map(conflicts.map((conflict) => [conflict.alarmId, conflict]));
			w.conflicts.forEach((drawn, id) => {
				if (!wanted.has(id)) {
					removeConflict(w, drawn);
					w.conflicts.delete(id);
				}
			});
			wanted.forEach((conflict, id) => {
				const drawn = w.conflicts.get(id);
				const tone = conflict.severity === 'CRITICAL' ? '--crit' : '--warn';
				const fade = conflict.stale ? 0.5 : 1;
				const line = drawn?.line ?? line3d(w, [], stroke(Cesium.Color.WHITE.clone(), 1.5));
				const dash = (old) => {
					const wantedDash = old ?? (conflict.approach ? line3d(w, [], stroke(Cesium.Color.WHITE.clone(), 1.5, true)) : null);
					if (wantedDash) {
						wantedDash.show = conflict.approach !== null;
						wantedDash.material.uniforms.color = token(tone, 0.85 * fade);
					}
					return wantedDash;
				};
				line.material.uniforms.color = token(tone, 0.95 * fade);
				w.conflicts.set(id, { conflict, line, dash1: dash(drawn?.dash1), dash2: dash(drawn?.dash2), tone });
				w.dirty = true;
			});
		}

		/** A cylinder in the drone's own east-north-up axes, round its position (placeGuards moves it). */
		function createGuard(w, { radius, halfHeight, tone, fill, dashed: isDashed }, fade) {
			const edges = w.scene.primitives.add(new Cesium.PolylineCollection());
			const ring = (z) => Array.from({ length: 65 }, (_, i) => {
				const angle = i / 64 * 2 * Math.PI;
				return new Cesium.Cartesian3(radius * Math.sin(angle), radius * Math.cos(angle), z);
			});
			const c = token(tone, 0.9 * fade);
			[-halfHeight, halfHeight].forEach((z) => edges.add({ positions: ring(z), ...stroke(c, 1.5, isDashed) }));
			const body = fill === 0 ? null : w.scene.primitives.add(new Cesium.Primitive({
				geometryInstances: new Cesium.GeometryInstance({
					geometry: new Cesium.CylinderGeometry({ length: 2 * halfHeight, topRadius: radius, bottomRadius: radius, slices: 64,
						vertexFormat: Cesium.PerInstanceColorAppearance.FLAT_VERTEX_FORMAT }),
					attributes: { color: Cesium.ColorGeometryInstanceAttribute.fromColor(token(tone, fill * fade)) },
				}),
				appearance: new Cesium.PerInstanceColorAppearance({ flat: true, translucent: true, closed: true }),
				asynchronous: false, allowPicking: false,
			}));
			return { fill: body, edges, radius, halfHeight, tone };
		}

		function placeGuards(d) {
			if (d.guards.length === 0) {
				return;
			}
			const matrix = Cesium.Transforms.eastNorthUpToFixedFrame(d.position);
			d.guards.forEach(({ fill, edges }) => {
				edges.modelMatrix = matrix;
				if (fill) {
					fill.modelMatrix = matrix;
				}
			});
		}

		function removeConflict(w, { line, dash1, dash2 }) {
			[line, dash1, dash2].forEach((l) => l && w.lines.remove(l));
			w.dirty = true;
		}

		const middle = (a, b) => Cesium.Cartesian3.midpoint(a, b, new Cesium.Cartesian3());

		/** The lines between warned pairs, and to where their closest approach is predicted; every frame something moved. */
		function placeConflicts(w) {
			w.conflicts.forEach((drawn) => {
				const { conflict, line, dash1, dash2 } = drawn;
				const a = w.drones.get(conflict.droneId);
				const b = w.drones.get(conflict.peerDroneId);
				const visible = Boolean(a?.drawn && b?.drawn);
				line.show = visible;
				drawn.middle = visible ? middle(a.position, b.position) : null;
				drawn.approach = null;
				if (visible) {
					line.positions = [a.position, b.position];
				}
				const ends = visible && conflict.approach ? [predicted(a, conflict.approach.cpa1), predicted(b, conflict.approach.cpa2)] : null;
				[dash1, dash2].forEach((dash, i) => {
					if (dash) {
						dash.show = Boolean(ends);
						if (ends) {
							dash.positions = [[a, b][i].position, ends[i]];
						}
					}
				});
				if (ends) {
					drawn.approach = middle(...ends);
				}
				// Between two refreshes the marks go with the drones.
				const between = w.marks.get(`conflict|${conflict.alarmId}`);
				if (between && drawn.middle) {
					between.position = drawn.middle;
				}
			});
		}

		/** The predicted place has its altitude above the sea; the drone's own two altitudes tell how high that is here. */
		function predicted(d, { lat, lon, altMsl }) {
			const own = d.state.position?.altMsl;
			return at(lat, lon, own == null || altMsl == null ? d.height : d.height + altMsl - own);
		}

		// --- Estimated impact point ------------------------------------------------------------------------------------

		function removeImpact(w, d) {
			if (d.impact) {
				[d.impact.line, d.impact.ring].forEach((line) => w.lines.remove(line));
				d.impact = null;
			}
		}

		/** The drawn ground's height now, without waiting for the terrain; the other height where it is not loaded. */
		function drawnGround(w, { lat, lon }, otherwise) {
			return w.terrain.kind === 'FLAT' ? 0 : w.scene.globe.getHeight(Cesium.Cartographic.fromDegrees(lon, lat)) ?? otherwise;
		}

		/** Only of a drone that cannot make it home (map.js): the way down to the point, and how uncertain it is. */
		function updateImpact(w, d, impact) {
			const key = impact ? [impact.lat, impact.lon, impact.radiusM, hooks.isStale(d.state), w.scene.globe.tilesLoaded].join('|') : '';
			if (d.impactKey === key) {
				return;
			}
			d.impactKey = key;
			removeImpact(w, d);
			w.dirty = true;
			if (!impact) {
				return;
			}
			const fade = hooks.isStale(d.state) ? 0.5 : 1;
			const ground = drawnGround(w, impact, d.homeGround);
			const end = at(impact.lat, impact.lon, ground);
			const ring = Logic.circlePoints(impact, impact.radiusM)
				.map((p) => at(p.lat, p.lon, drawnGround(w, p, ground) + GROUND_LIFT_M));
			d.impact = {
				end,
				line: line3d(w, [d.position, end], stroke(token('--crit', 0.9 * fade), 2, true)),
				ring: line3d(w, closed(ring), stroke(token('--crit', 0.8 * fade), 1.5, true)),
			};
		}

		// --- No-fly zones and autopilot limits ----------------------------------------------------------------------------

		function removeZone(w, zone) {
			zone.primitives.forEach((primitive) => w.scene.primitives.remove(primitive));
			zone.lines.forEach((line) => w.lines.remove(line));
			w.dirty = true;
		}

		/** A GeoJSON ring as { lat, lon, corner }, without its repeated end and with points along its edges. */
		function ringPoints(ring) {
			const corners = ring.slice(0, -1).map(([lon, lat]) => ({ lat, lon }));
			const length = corners.reduce((sum, corner, i) => sum + Logic.distanceM(corner, corners[(i + 1) % corners.length]), 0);
			const step = Math.max(ZONE_STEP_M, length / ZONE_MAX_POINTS);
			return corners.flatMap((corner, i) => Logic.alongLeg(corner, corners[(i + 1) % corners.length], step).slice(0, -1)
				.map(({ lat, lon }, j) => ({ lat, lon, corner: j === 0 })));
		}

		/** The sea's height near a place, by the drones' homes. */
		const seaNear = (w, place) => Logic.seaLevel([...w.drones.values()].filter((d) => d.homePlace && d.homeGround !== null)
			.map((d) => ({ ...d.homePlace, ground: d.homeGround, altMsl: d.homeAltMsl })), place);

		/** Zones are drawn anew when one changed or the ground under it became known. */
		function updateZones(w) {
			const { zones } = hooks.zones();
			const wanted = new Map(zones.map((zone) => [zone.feature.properties.id, zone]));
			w.zones.forEach((drawn, id) => {
				if (!wanted.has(id)) {
					removeZone(w, drawn);
					w.zones.delete(id);
				}
			});
			wanted.forEach((zone, id) => {
				const { geometry, properties } = zone.feature;
				const sea = properties.altitudeRef === 'MSL' ? seaNear(w, { lat: geometry.coordinates[0][0][1], lon: geometry.coordinates[0][0][0] })
					: null;
				const { kind, effective, floorM, ceilingM, altitudeRef } = properties;
				const key = JSON.stringify([kind, effective, floorM, ceilingM, altitudeRef, sea, zone.selected, zone.label, geometry.coordinates]);
				if (w.zones.get(id)?.key === key) {
					return;
				}
				const rings = geometry.coordinates.map(ringPoints);
				const grounds = groundsAt(w, rings.flat());
				if (grounds.includes(null)) {
					return;
				}
				if (w.zones.has(id)) {
					removeZone(w, w.zones.get(id));
				}
				w.zones.set(id, { key, ...drawZone(w, zone, rings, grounds, sea) });
			});
			const notes = [...w.zones.values()].filter((zone) => zone.unplaced).map((zone) => zone.name);
			zoneNoteEl.hidden = notes.length === 0;
			zoneNoteEl.textContent = `Yüksekliği çizilemiyor (deniz seviyesi için home bilinmiyor): ${notes.join(', ')}`;
		}

		/** The walls, the lid and, off the ground, the floor of the zone; its edges; without a ceiling neither lid nor top edge. */
		function drawZone(w, { feature, label, selected }, rings, grounds, sea) {
			const { properties } = feature;
			const tone = properties.effective ? ZONE_TONES[properties.kind] ?? ZONE_TONES.TEMPORARY : '--text-3';
			const fill = token(tone, properties.effective ? ZONE_FILL : ZONE_PASSIVE_FILL);
			const width = Logic.zoneLineWidth(terrainColor, properties, selected);
			const edge = (isTop) => stroke(token(tone, isTop ? 0.9 : 1), width,
				!(properties.effective && properties.kind === 'PERMANENT'));
			const lines = [];
			const geometries = [];
			let unplaced = false;
			let open = false;
			let offset = 0;
			const outlines = rings.map((points) => {
				const own = grounds.slice(offset, offset + points.length);
				offset += points.length;
				const reached = own.map((ground) => Logic.zoneSpan(properties, ground, sea));
				// Where only a part of the zone is under the ground, the rest is drawn.
				const spans = reached.map((span, i) => span ?? { bottom: own[i], top: own[i] + 1, open: false });
				if (reached.every((span) => span === null)) {
					// The sea level is not known, or all of it is under the ground: only the outline on the ground.
					unplaced ||= sea === null;
					lines.push(line3d(w, closed(points.map((p, i) => at(p.lat, p.lon, own[i] + GROUND_LIFT_M))), edge(false)));
					return null;
				}
				open = spans[0].open;
				const raised = spans.map((span, i) => span.bottom > own[i] + 1);
				const bottom = points.map((p, i) => at(p.lat, p.lon, spans[i].bottom + (raised[i] ? 0 : GROUND_LIFT_M)));
				const top = points.map((p, i) => at(p.lat, p.lon, spans[i].top));
				lines.push(line3d(w, closed(bottom), edge(false)));
				if (!open) {
					lines.push(line3d(w, closed(top), edge(true)));
				}
				if (points.filter((p) => p.corner).length <= ZONE_MAX_UPRIGHTS) {
					points.forEach((p, i) => p.corner && lines.push(line3d(w, [bottom[i], top[i]], stroke(token(tone, 0.5), 1))));
				}
				geometries.push(new Cesium.WallGeometry({
					positions: closed(top), maximumHeights: closed(spans.map((span) => span.top)),
					// On the ground the walls start under it, so no gap shows between two points.
					minimumHeights: closed(spans.map((span, i) => (raised[i] ? span.bottom : span.bottom - 20))),
					granularity: Math.PI, vertexFormat: Cesium.PerInstanceColorAppearance.FLAT_VERTEX_FORMAT,
				}));
				return { bottom, top, raised: raised.every(Boolean) };
			});
			const lid = (name) => new Cesium.PolygonGeometry({
				polygonHierarchy: new Cesium.PolygonHierarchy(outlines[0][name],
					outlines.slice(1).filter(Boolean).map((hole) => new Cesium.PolygonHierarchy(hole[name]))),
				perPositionHeight: true, vertexFormat: Cesium.PerInstanceColorAppearance.FLAT_VERTEX_FORMAT,
			});
			if (outlines[0] && !open) {
				geometries.push(lid('top'));
			}
			if (outlines[0]?.raised) {
				geometries.push(lid('bottom'));
			}
			const primitives = geometries.map((geometry) => w.scene.primitives.add(new Cesium.Primitive({
				geometryInstances: new Cesium.GeometryInstance({ geometry,
					attributes: { color: Cesium.ColorGeometryInstanceAttribute.fromColor(fill) } }),
				appearance: new Cesium.PerInstanceColorAppearance({ flat: true, translucent: true, closed: false }),
				asynchronous: false, allowPicking: false,
			})));
			w.dirty = true;
			const lats = rings[0].map((p) => p.lat);
			const lons = rings[0].map((p) => p.lon);
			const ground = grounds.slice(0, rings[0].length).reduce((sum, g) => sum + g, 0) / rings[0].length;
			const span = Logic.zoneSpan(properties, ground, sea);
			return {
				primitives, lines, name: properties.name, unplaced, open,
				className: `geofence-label kind-${String(properties.kind).toLowerCase()}${properties.effective ? '' : ' passive'}`,
				label: `${label} · ${Ui.escapeHtml(Logic.zoneAltitudeText(properties))}`,
				// An open one's top is not its top: the label stays low.
				place: at((Math.min(...lats) + Math.max(...lats)) / 2, (Math.min(...lons) + Math.max(...lons)) / 2,
					span === null ? ground : (span.open ? span.bottom + 100 : span.top)),
			};
		}

		function removeFence(w) {
			w.fence?.lines.forEach((line) => w.lines.remove(line));
			w.fence = null;
			w.dirty = true;
		}

		/** The selected drone's autopilot limits: thin black and white dashes on the ground (DESIGN.md 6). */
		function updateFence(w) {
			const fence = hooks.fences();
			if ((w.fence?.key ?? null) === (fence?.key ?? null)) {
				return;
			}
			const rings = (fence?.polygons.features ?? []).flatMap(({ geometry }) => geometry.coordinates).map(ringPoints);
			const grounds = groundsAt(w, rings.flat());
			if (grounds.includes(null)) {
				return;
			}
			removeFence(w);
			if (fence) {
				let i = 0;
				w.fence = { key: fence.key, lines: rings.map((points) => line3d(w,
					closed(points.map((p) => at(p.lat, p.lon, grounds[i++] + GROUND_LIFT_M))), { width: 1.5,
						material: Cesium.Material.fromType('PolylineDash', { color: token('--fence-line'), gapColor: token('--bg-0'),
							dashLength: 10 }) })) };
			}
		}

		// --- Marks: HTML at places of the scene ----------------------------------------------------------------------------

		/** Puts or keeps a mark; those of a higher rank hide the ones they would lie over. Not kept until sweepMarks(): gone. */
		function mark(w, key, { position, className, html, rank = 0, center = false }) {
			let m = w.marks.get(key);
			if (!m) {
				m = { el: document.createElement('div'), html: null };
				m.el.hidden = true;
				marksEl.append(m.el);
				w.marks.set(key, m);
				w.dirty = true;
			}
			if (m.el.className !== className) {
				m.el.className = className;
				m.size = null;
			}
			if (m.html !== html) {
				m.html = html;
				m.el.innerHTML = html;
				m.size = null;
				w.dirty = true;
			}
			if (!m.position || !Cesium.Cartesian3.equals(m.position, position)) {
				m.position = position;
				w.dirty = true;
			}
			Object.assign(m, { rank, center, round: w.markRound });
		}

		function sweepMarks(w) {
			w.marks.forEach((m, key) => {
				if (m.round !== w.markRound) {
					m.el.remove();
					w.marks.delete(key);
					w.dirty = true;
				}
			});
		}

		/** Everything that has a text or symbol of its own. */
		function markPlaces(w) {
			placeConflicts(w);
			w.conflicts.forEach(({ conflict, middle: between, approach, tone }, id) => {
				const look = `${tone.slice(2)}${conflict.stale ? ' is-stale' : ''}`;
				if (between) {
					mark(w, `conflict|${id}`, { position: between, className: `scene-mark conflict-label ${look}`,
						html: Ui.escapeHtml(conflict.label), rank: 5 });
				}
				if (approach) {
					mark(w, `approach|${id}`, { position: approach, className: `scene-mark conflict-mark ${look}`, html: APPROACH_ICON,
						rank: 9, center: true });
					mark(w, `approach-label|${id}`, { position: approach, className: `scene-mark conflict-label ${look}`,
						html: Ui.escapeHtml(conflict.approach.label), rank: 4 });
				}
			});
			const homes = new Set();
			hooks.entries().forEach(({ state, impact }) => {
				const d = w.drones.get(state.droneId);
				if (d?.impact && impact) {
					const stale = hooks.isStale(state) ? ' is-stale' : '';
					mark(w, `impact|${d.droneId}`, { position: d.impact.end, className: `scene-mark impact-mark${stale}`, html: IMPACT_ICON,
						rank: 9, center: true });
					mark(w, `impact-label|${d.droneId}`, { position: d.impact.end, className: `scene-mark impact-label${stale}`,
						html: impact.lines.map((text) => Ui.escapeHtml(text)).join('<br>'), rank: 5 });
				}
				// Drones with the same home and altitude share one text.
				if (d?.rtlTop && !homes.has(d.rtlKey)) {
					homes.add(d.rtlKey);
					mark(w, `rtl|${d.rtlKey}`, { position: d.rtlTop.position, className: 'scene-mark rtl-label',
						html: Ui.escapeHtml(d.rtlTop.text), rank: 2 });
				}
			});
			hooks.targets().forEach(({ key, droneId, lat, lon }) => {
				const [ground] = groundsAt(w, [{ lat, lon }]);
				if (ground !== null) {
					mark(w, `target|${key}`, { position: at(lat, lon, ground), className: 'scene-mark goto-target',
						html: `<span style="--drone-color: ${hooks.droneColor(droneId)}"></span>`, rank: 9, center: true });
				}
			});
			w.zones.forEach((zone, id) => mark(w, `zone|${id}`, { position: zone.place, className: `scene-mark ${zone.className}`,
				html: zone.label, rank: 1, center: true }));
		}

		/**
		 * After every drawn frame, round the drones' labels (taken). Symbols (rank 9) always show where they are. A text that
		 * would lie over a more important one moves up or down when it is a warning (WARNING_RANK), else it is not shown.
		 */
		function placeSceneMarks(w, width, height, taken) {
			const visible = [];
			w.marks.forEach((m) => {
				const p = Cesium.SceneTransforms.worldToWindowCoordinates(w.scene, m.position);
				const shown = Boolean(p) && p.x > -100 && p.x < width + 100 && p.y > -50 && p.y < height + 50;
				m.el.hidden = !shown;
				if (shown) {
					visible.push({ m, p });
				}
			});
			visible.sort((a, b) => b.m.rank - a.m.rank).forEach(({ m, p }) => {
				m.size ??= { width: m.el.offsetWidth, height: m.el.offsetHeight };
				const left = Math.round(m.center ? p.x - m.size.width / 2 : p.x + 12);
				const top = Math.round(p.y - m.size.height / 2);
				const at0 = (dy) => ({ left, top: top + dy, right: left + m.size.width, bottom: top + dy + m.size.height });
				const free = (rect) => m.rank === 9
					|| !taken.some((o) => rect.left < o.right && o.left < rect.right && rect.top < o.bottom && o.top < rect.bottom);
				const shifts = m.rank >= WARNING_RANK && m.rank < 9 ? [0, 22, -22, 44, -44, 66, -66] : [0];
				const dy = shifts.find((shift) => free(at0(shift))) ?? (m.rank >= WARNING_RANK ? 0 : null);
				m.el.hidden = dy === null;
				if (dy !== null) {
					m.el.style.transform = `translate(${left}px, ${top + dy}px)`;
					taken.push(at0(dy));
				}
			});
		}

		function updateGround(w, d) {
			const height = w.terrain.kind === 'FLAT' ? 0
				: w.scene.globe.getHeight(Cesium.Cartographic.fromDegrees(d.drawn.lon, d.drawn.lat));
			if (height !== undefined && Math.abs(height - (d.ground ?? Infinity)) > 0.5) {
				d.ground = height;
				d.replace = true;
			}
		}

		function isOccluded(w, d) {
			const from = w.scene.camera.positionWC;
			const direction = Cesium.Cartesian3.subtract(d.position, from, new Cesium.Cartesian3());
			Cesium.Cartesian3.normalize(direction, direction);
			const hit = w.scene.globe.pick(new Cesium.Ray(from, direction), w.scene);
			return Logic.isBehindTerrain(d.distance, hit ? Cesium.Cartesian3.distance(from, hit) : null);
		}

		function setImage(billboard, key, make) {
			if (billboard.imageKey !== key) {
				billboard.imageKey = key;
				billboard.setImage(key, make());
			}
		}

		/** Changes the look only when something of it changed: every write makes Cesium draw. */
		function styleDrone(w, d) {
			const { state } = d;
			const stale = hooks.isStale(state);
			const selected = hooks.selectedId() === d.droneId;
			let shown = Logic.representation(d.distance, d.occluded, config);
			if (shown === 'model' && !d.modelReady) {
				shown = 'icon';
			}
			const symbol = hooks.symbol(state);
			const heading = symbol.turns ? Math.round((d.drawn.heading ?? 0) - Cesium.Math.toDegrees(w.scene.camera.heading)) : 0;
			const uav = hooks.droneColor(d.droneId);
			const key = [shown, stale, selected, d.occluded, symbol.key, heading, uav, w.theme].join('|');
			if (d.styleKey !== key) {
				d.styleKey = key;
				d.shown = shown;
				d.el.style.setProperty('--drone-color', uav);
				const alpha = stale || d.occluded ? 0.5 : 1;
				if (d.model) {
					d.model.show = shown === 'model';
					d.model.color = Cesium.Color.WHITE.withAlpha(alpha);
					d.model.silhouetteColor = selected ? token('--accent', alpha) : color(uav, alpha);
					d.model.silhouetteSize = selected ? 2 : 1;
				}
				d.icon.show = shown === 'icon';
				setImage(d.icon, symbol.key, () => symbol.url);
				d.icon.width = symbol.width;
				d.icon.height = symbol.height;
				d.icon.pixelOffset = new Cesium.Cartesian2(symbol.offsetX, symbol.offsetY);
				d.icon.rotation = -Cesium.Math.toRadians(heading);
				d.icon.color = Cesium.Color.WHITE.withAlpha(alpha);
				d.point.show = shown === 'point';
				d.point.color = color(uav, alpha);
				d.line.show = true;
				d.line.material.uniforms.color = color(uav, stale ? 0.3 : 0.6);
				d.foot.show = !d.occluded;
				d.foot.outlineColor = color(uav, stale ? 0.5 : 1);
				w.dirty = true;
			}
			styleMark(w, d, stale, selected);
		}

		/** The label over the canvas; placeMarks() moves it with the drone. */
		function styleMark(w, d, stale, selected) {
			const { state } = d;
			const className = `drone-mark status-${state.linkStatus.toLowerCase()}${selected && d.shown !== 'model' ? ' selected' : ''}`
				+ `${hooks.hasCritical(d.droneId) ? ' has-critical' : ''}${d.occluded ? ' occluded' : ''}`;
			if (d.el.className !== className) {
				d.el.className = className;
			}
			const text = hooks.markerText(state) + (d.occluded ? ' (arazi arkasında)' : '');
			const level = !Logic.modelAngles(d.drawn.heading, d.drawn.pitch, d.drawn.roll).attitudeKnown;
			const age = [stale ? hooks.ageText(state) : null, level && d.shown === 'model' ? 'yatış bilinmiyor' : null]
				.filter(Boolean).join(' · ');
			const agl = w.terrain.kind === 'ION' && d.ground !== null ? Math.round(d.height - d.ground) : null;
			const title = `Kalkışa göre ${Math.round(d.drawn.altRel)} m${agl === null ? '' : ` · yerden ${agl} m (harita arazisi)`}`
				+ (level ? ' · yatış bilinmiyor, model düz çizilir' : '');
			if (d.labelEl.textContent !== text || d.ageEl.textContent !== age) {
				d.labelEl.textContent = text;
				d.ageEl.textContent = age;
			}
			if (d.labelEl.title !== title) {
				d.labelEl.title = title;
			}
		}

		/** Measured only when the text changed: that makes the browser lay the page out. */
		function labelWidth(d) {
			if (d.widthOf !== d.labelEl.textContent) {
				d.widthOf = d.labelEl.textContent;
				d.width = d.labelEl.offsetWidth;
			}
			return d.width;
		}

		/** After every drawn frame: the labels at their drones, those of close ones stacked as on the 2D map. */
		function placeMarks(w) {
			const width = w.viewer.canvas.clientWidth;
			const height = w.viewer.canvas.clientHeight;
			const shown = [];
			w.drones.forEach((d) => {
				const p = d.drawn && d.shown && Cesium.SceneTransforms.worldToWindowCoordinates(w.scene, d.position);
				const visible = Boolean(p) && p.x > -200 && p.x < width + 50 && p.y > -50 && p.y < height + 50;
				d.el.hidden = !visible;
				if (visible) {
					d.el.style.transform = `translate(${p.x.toFixed(1)}px, ${p.y.toFixed(1)}px)`;
					shown.push({ id: d.droneId, x: p.x, y: p.y, labelLeft: d.shown === 'model' ? 32 : 26,
						stale: d.ageEl.textContent !== '' });
				}
			});
			const taken = [];
			const offsets = MissionLogic.labelOffsets(shown);
			shown.forEach(({ id }) => {
				const { dx, dy, leader } = offsets[id];
				const { labelEl, ageEl, leaderEl } = w.drones.get(id);
				const { x, y } = shown.find((s) => s.id === id);
				const width = labelWidth(w.drones.get(id));
				taken.push({ left: x + dx, top: y + dy, right: x + dx + width, bottom: y + dy + 2 * MissionLogic.LABEL_MID_PX - 2 * MissionLogic.LABEL_TOP_PX });
				labelEl.style.left = `${Math.round(dx)}px`;
				labelEl.style.top = `${Math.round(dy)}px`;
				ageEl.style.left = `${Math.round(dx)}px`;
				ageEl.style.top = `${Math.round(dy + MissionLogic.LABEL_AGE_TOP_PX)}px`;
				leaderEl.hidden = !leader;
				if (leader) {
					const y = dy + MissionLogic.LABEL_MID_PX;
					leaderEl.style.width = `${Math.hypot(dx, y)}px`;
					leaderEl.style.transform = `rotate(${Math.atan2(y, dx)}rad)`;
				}
			});
			placeSceneMarks(w, width, height, taken);
		}

		// --- Trails and routes ----------------------------------------------------------------------------------

		/**
		 * The trail once a second or when its look changed, a replay's whenever its playhead moved; its last piece up to the
		 * drone moves with it (moveDrone).
		 */
		function updateTrail(w, d, { segments, pieces: recorded, pieceKey }, { visible, durationMs }) {
			// Trail points have the browser's receive times; the drone is drawn that much behind them.
			const now = Date.now() - Logic.DRAW_DELAY_MS;
			const stale = hooks.isStale(d.state);
			const key = visible ? [recorded ? pieceKey : Math.floor(now / 1000), stale, durationMs].join('|') : 'hidden';
			if (d.trailKey === key) {
				return;
			}
			d.trailKey = key;
			const opacity = stale ? TRAIL_OPACITY / 2 : TRAIL_OPACITY;
			const parts = trailParts();
			const pieces = Logic.trailPieces(parts, opacity);
			const uav = hooks.droneColor(d.droneId);
			while (d.trail.length < pieces.length) {
				d.trail.push(w.trailLines.add({ positions: [], width: TRAIL_WIDTH, show: false, material: solid(Cesium.Color.WHITE.clone()) }));
			}
			d.trail.forEach((line, i) => {
				const piece = pieces[i];
				line.show = Boolean(piece);
				if (piece) {
					line.positions = piece.points;
					line.material.uniforms.color = color(uav, piece.opacity);
				}
			});
			d.trailEnd = parts.at(-1)?.at(-1) ?? null;
			d.tail.show = d.trailEnd !== null;
			if (d.trailEnd) {
				d.tail.positions = [d.trailEnd, d.position];
				d.tail.material.uniforms.color = color(uav, opacity);
			}
			w.dirty = true;

			function trailParts() {
				if (!visible) {
					return [];
				}
				if (recorded) {
					return Logic.thinPieces(recorded()).map((piece) => piece.map((p) => at(p.lat, p.lon, d.homeGround + p.altRel)));
				}
				// A segment starts with the last point of the one before it.
				const all = segments.flatMap((segment, i) => (i === 0 ? segment.points : segment.points.slice(1)));
				return [Logic.thinTrail(all, now - durationMs, now).map((p) => at(p.latLng.lat, p.latLng.lng, d.homeGround + p.altRel))];
			}
		}

		function removeRoute(w, route) {
			route.lines.forEach((line) => w.routeLines.remove(line));
			route.marks.forEach((mark) => w.billboards.remove(mark));
			w.dirty = true;
		}

		/** The planned routes, drawn anew when one changed or the ground under it became known. */
		function updateRoutes(w) {
			const wanted = new Map(hooks.routes().map((route) => [route.id, route]));
			w.routes.forEach((drawn, id) => {
				if (!wanted.has(id)) {
					removeRoute(w, drawn);
					w.routes.delete(id);
				}
			});
			wanted.forEach((route, id) => {
				const { droneId } = route;
				const homeGround = w.drones.get(droneId)?.homeGround ?? null;
				const selected = route.numbered === 'always' || (route.numbered && hooks.selectedId() === droneId);
				const key = [route.key, route.frame, homeGround, selected].join('|');
				if (w.routes.get(id)?.key === key) {
					return;
				}
				const legs = route.legs.map((leg) => ({ ...leg, along: Logic.alongLeg(route.points[leg.from], route.points[leg.to]) }));
				const grounds = groundsAt(w, [...route.points, ...legs.flatMap((leg) => leg.along)]);
				if (grounds.includes(null) || (route.frame !== 'TERRAIN' && homeGround === null)) {
					return;
				}
				if (w.routes.has(id)) {
					removeRoute(w, w.routes.get(id));
				}
				w.routes.set(id, drawRoute(w, route, legs, grounds, homeGround, selected, key));
			});
		}

		/** Legs in their styles, and every waypoint at its altitude with a faint line down; numbered for the selected drone. */
		function drawRoute(w, route, legs, grounds, homeGround, selected, key) {
			const uav = route.tone ? Ui.color(route.tone) : hooks.droneColor(route.droneId);
			const height = (i, alt) => Logic.waypointHeight(route.frame, homeGround, grounds[i], alt);
			let offset = route.points.length;
			const lines = legs.map(({ along, kind }) => {
				const { width, opacity, dash, tone } = LEG_STYLES[kind];
				const positions = along.map((p, i) => at(p.lat, p.lon, height(offset + i, p.alt)));
				offset += along.length;
				return w.routeLines.add({ positions, ...stroke(tone ? token(tone, opacity) : color(uav, opacity), width, dash) });
			});
			const marks = route.points.map((p, i) => {
				const top = at(p.lat, p.lon, height(i, p.alt));
				lines.push(w.routeLines.add({ positions: [top, at(p.lat, p.lon, grounds[i])],
					...stroke(color(uav, 0.35), 1) }));
				const mark = w.billboards.add({ position: top, disableDepthTestDistance: 5000 });
				const text = selected ? String(i + 1) : '';
				setImage(mark, `waypoint|${text}|${uav}|${w.theme}`, () => waypointImage(text, uav));
				return mark;
			});
			w.dirty = true;
			return { droneId: route.droneId, key, lines, marks };
		}

		function drawImage(size, draw) {
			const canvas = document.createElement('canvas');
			canvas.width = size;
			canvas.height = size;
			draw(canvas.getContext('2d'));
			return canvas;
		}

		function disc(g, center, radius, fill, stroke, width) {
			g.beginPath();
			g.arc(center, center, radius, 0, 2 * Math.PI);
			g.fillStyle = fill;
			g.fill();
			g.strokeStyle = stroke;
			g.lineWidth = width;
			g.stroke();
		}

		const waypointImage = (text, uav) => drawImage(text ? 22 : 10, (g) => {
			const center = text ? 11 : 5;
			disc(g, center, center - 1.5, Ui.color('--bg-1'), uav, 1.5);
			g.fillStyle = Ui.color('--text-1');
			g.font = '600 11px "JetBrains Mono", monospace';
			g.textAlign = 'center';
			g.textBaseline = 'middle';
			g.fillText(text, center, center + 0.5);
		});

		/** The i-home icon on a disc, so it reads on every ground. */
		const homeImage = () => drawImage(24, (g) => {
			disc(g, 12, 11, Ui.color('--bg-1'), Ui.color('--text-2'), 1);
			g.translate(4, 3.5);
			g.scale(16 / 24, 16 / 24);
			g.strokeStyle = Ui.color('--text-1');
			g.lineWidth = 2;
			document.querySelectorAll('#i-home path').forEach((path) => g.stroke(new Path2D(path.getAttribute('d'))));
		});

		// --- Camera ------------------------------------------------------------------------------------------------

		/** The drone the chase camera would follow, or null. */
		const followable = () => world?.drones.get(hooks.selectedId())?.drawn ? world.drones.get(hooks.selectedId()) : null;

		function setCamera(mode) {
			if (!open || (mode === 'follow' && !followable())) {
				return;
			}
			const { camera, screenSpaceCameraController: controller } = world.scene;
			camera.cancelFlight();
			camera.lookAtTransform(Cesium.Matrix4.IDENTITY);
			// What the screen shows stays in the middle when the camera goes above it, or comes down from there.
			const view = lookedAt(world);
			cameraMode = mode;
			world.follow = mode === 'follow' ? { ...Logic.FOLLOW_START } : null;
			world.followSet = null;
			controller.enableTilt = mode !== 'top';
			controller.enableLook = mode !== 'top';
			if (mode === 'top' && view) {
				lookAt(world, view.target, { heading: 0, pitch: -90, range: view.range });
			}
			world.dirty = true;
			renderCameraButtons();
		}

		function nextCamera() {
			const i = CAMERAS.indexOf(cameraMode);
			setCamera([1, 2].map((step) => CAMERAS[(i + step) % 3]).find((mode) => mode !== 'follow' || followable()));
		}

		/** Turns the camera to the target; it stays free to move afterwards. */
		function lookAt(w, target, angles) {
			const { x, y, z } = Logic.cameraOffset(angles);
			const { camera } = w.scene;
			camera.lookAtTransform(Cesium.Transforms.eastNorthUpToFixedFrame(target), new Cesium.Cartesian3(x, y, z));
			camera.lookAtTransform(Cesium.Matrix4.IDENTITY);
		}

		/** The ground in the middle of the screen and how far it is, or null when that is the sky. */
		function lookedAt(w) {
			const { camera, globe } = w.scene;
			const canvas = w.viewer.canvas;
			const middle = new Cesium.Cartesian2(canvas.clientWidth / 2, canvas.clientHeight / 2);
			const target = globe.pick(camera.getPickRay(middle), w.scene) ?? camera.pickEllipsoid(middle);
			return target ? { target, range: Cesium.Cartesian3.distance(camera.positionWC, target) } : null;
		}

		/** What the 2D map should show: the followed drone, or the middle of the screen, or what is under the camera. */
		function currentView() {
			const w = world;
			const followed = cameraMode === 'follow' ? followable() : null;
			const view = followed ? { target: followed.position, range: followed.distance } : lookedAt(w);
			const place = Cesium.Cartographic.fromCartesian(view?.target ?? w.scene.camera.positionWC);
			const lat = Cesium.Math.toDegrees(place.latitude);
			const lon = Cesium.Math.toDegrees(place.longitude);
			const range = view?.range ?? w.scene.camera.positionCartographic.height;
			return { lat, lon, zoom: Logic.rangeToZoom(range, lat, w.viewer.canvas.clientHeight, w.scene.camera.frustum.fovy) };
		}

		/** On opening: the 2D map's middle at its scale; the camera as it was when the 2D map has not moved since. */
		async function placeCamera(mine) {
			const w = world;
			const view = hooks.mapView();
			w.viewer.resize();
			const left = w.leftCamera;
			if (left && left.view.zoom === view.zoom && Logic.distanceM(left.view, view) < 5) {
				w.scene.camera.setView({ destination: left.position, orientation: { direction: left.direction, up: left.up } });
				world.followSet = null;
				return;
			}
			if (cameraMode === 'follow') {
				cameraMode = 'free';
				w.follow = null;
			}
			let ground = groundsAt(w, [view])[0];
			for (let i = 0; ground === null && i < 20 && mine === generation; i++) {
				await new Promise((resolve) => setTimeout(resolve, 100));
				[ground] = groundsAt(w, [view]);
			}
			const { frustum } = w.scene.camera;
			lookAt(w, at(view.lat, view.lon, ground ?? 0), { heading: 0, pitch: cameraMode === 'top' ? -90 : ENTER_PITCH,
				range: Logic.zoomToRange(view.zoom, view.lat, w.viewer.canvas.clientHeight, frustum.fovy) });
			setLight(w, at(view.lat, view.lon, 0));
		}

		/** A steady light from the south-west, high; the time of day has no meaning here. */
		function setLight(w, place) {
			const frame = Cesium.Transforms.eastNorthUpToFixedFrame(place);
			const direction = Cesium.Matrix4.multiplyByPointAsVector(frame,
				Cesium.Cartesian3.normalize(new Cesium.Cartesian3(0.4, 0.5, -1), new Cesium.Cartesian3()), new Cesium.Cartesian3());
			w.scene.light = new Cesium.DirectionalLight({ direction, intensity: 2.5 });
		}

		/** Every frame: the chase camera goes with its drone, the camera above stays upright and north up. */
		function steerCamera(w) {
			const { camera } = w.scene;
			if (cameraMode === 'follow') {
				const d = followable();
				if (!d) {
					return;
				}
				if (w.followSet && !Cesium.Cartesian3.equalsEpsilon(camera.position, w.followSet, 0, 0.01)) {
					// The operator turned or zoomed since the last frame: that is the new place behind the drone.
					w.follow = Logic.followOf(Logic.cameraAngles(camera.position), w.followHeading);
				}
				w.followHeading = d.drawn.heading ?? 0;
				const { x, y, z } = Logic.cameraOffset(Logic.followAngles(w.follow, w.followHeading));
				camera.lookAtTransform(Cesium.Transforms.eastNorthUpToFixedFrame(d.position), new Cesium.Cartesian3(x, y, z));
				w.followSet = Cesium.Cartesian3.clone(camera.position);
			} else if (cameraMode === 'top' && !w.flying) {
				const turned = Math.abs(Cesium.Math.negativePiToPi(camera.heading)) > 1e-3;
				if (turned || Math.abs(camera.pitch + Math.PI / 2) > 1e-3) {
					camera.setView({ destination: Cesium.Cartesian3.clone(camera.positionWC),
						orientation: { heading: 0, pitch: -Math.PI / 2, roll: 0 } });
				}
			}
		}

		function flyTo(points, minRange) {
			const w = world;
			const sphere = Cesium.BoundingSphere.fromPoints(points);
			const { camera } = w.scene;
			const fit = sphere.radius / Math.sin(Math.min(camera.frustum.fovy, camera.frustum.fov) / 2) * 1.2;
			w.flying = true;
			const done = () => {
				w.flying = false;
			};
			camera.flyToBoundingSphere(sphere, {
				offset: new Cesium.HeadingPitchRange(cameraMode === 'top' ? 0 : camera.heading,
					Cesium.Math.toRadians(cameraMode === 'top' ? -90 : FOCUS_PITCH), Math.max(fit, minRange)),
				duration: 0.8, complete: done, cancel: done,
			});
		}

		/** Drones into view; one the chase camera follows is there already. False when none is drawn. */
		function focusDrones(droneIds) {
			const drawn = droneIds.map((id) => world?.drones.get(id)).filter((d) => d?.drawn);
			if (!open || drawn.length === 0) {
				return false;
			}
			if (cameraMode === 'follow' && drawn.length === 1 && drawn[0].droneId === hooks.selectedId()) {
				return true;
			}
			if (cameraMode === 'follow') {
				setCamera('free');
			}
			flyTo(drawn.map((d) => d.position), drawn.length > 1 ? 0 : Math.min(FOCUS_RANGE_M, drawn[0].distance));
			return true;
		}

		/** A mission or zone into view, by the corners { lat, lon } of its box. */
		function focusPlaces(places) {
			if (!open) {
				return false;
			}
			if (cameraMode === 'follow') {
				setCamera('free');
			}
			const ground = lookedAt(world);
			const height = ground ? Cesium.Cartographic.fromCartesian(ground.target).height : 0;
			flyTo(places.map(({ lat, lon }) => at(lat, lon, height)), 500);
			return true;
		}

		/** Why no place on the ground can be picked in 3D now, or null; only known once 3D is open. */
		const pickBlock = () => (open && world.terrain.kind !== 'ION'
			? "Arazi verisi yok: hedef ve görev noktası 3D'de seçilemez, 2D'ye geçin (V)" : null);

		/**
		 * The clicked place on the terrain, or the reason why there is none. Coarse terrain, before its finer tiles are
		 * there, could be hit well beside what is under the pointer, so that waits.
		 */
		function groundPlace(position) {
			const { scene } = world;
			const hit = scene.globe.pick(scene.camera.getPickRay(position), scene);
			if (!scene.globe.tilesLoaded) {
				return { reason: 'Arazi hâlâ yükleniyor; biraz sonra yeniden tıklayın' };
			}
			if (!hit) {
				return { reason: 'Tıklanan yerde arazi yok (gökyüzü); araziye tıklayın' };
			}
			const place = Cesium.Cartographic.fromCartesian(hit);
			return { place: { lat: Cesium.Math.toDegrees(place.latitude), lon: Cesium.Math.toDegrees(place.longitude) } };
		}

		function pick(position) {
			if (hooks.wantsGround()) {
				const block = pickBlock();
				const { place, reason } = block ? { reason: block } : groundPlace(position);
				if (place) {
					hooks.onGround(place);
					world.slowAt = -Infinity;
				} else {
					hooks.toast('failed', '3D hedef seçimi', 'Nokta alınamadı', reason, TOAST_MS / 2);
				}
				return;
			}
			const picked = world.scene.pick(position, 12, 12);
			if (picked?.id?.droneId != null) {
				hooks.select(picked.id.droneId);
			}
		}

		// --- Speed ----------------------------------------------------------------------------------------------------

		/** Only frames drawn right after another count: a still scene draws none, which is not slow. */
		function measureFrame(w) {
			const now = performance.now();
			const ms = w.lastRenderAt === null ? null : now - w.lastRenderAt;
			w.lastRenderAt = now;
			w.rendered = true;
			if (ms !== null && w.scene.globe.tilesLoaded) {
				w.frames.push({ at: now, ms });
			}
			while (w.frames.length > 0 && now - w.frames[0].at > Logic.FPS_WINDOW_MS) {
				w.frames.shift();
			}
		}

		function checkSpeed(w) {
			if (qualityWarned || lowQuality || !Logic.isTooSlow(w.frames)) {
				return;
			}
			qualityWarned = true;
			setLowQuality(true);
			hooks.toast('pending', '3D yavaş', "DÜŞÜK KALİTE'ye geçildi", "Katmanlar'dan geri alınabilir. Windows grafik "
				+ 'ayarlarından tarayıcı için "Yüksek performans" seçilmesi önerilir.', TOAST_MS);
		}

		function setLowQuality(on) {
			lowQuality = on;
			lowQualityEl.checked = on;
			if (world) {
				applyQuality(world);
				world.frames = [];
			}
		}

		// --- Terrain color ----------------------------------------------------------------------------------------------

		function readTerrainColor() {
			try {
				return Logic.terrainColorOf(localStorage.getItem(TERRAIN_COLOR_KEY));
			} catch {
				// Storage may be unavailable (private mode, blocked site data).
				return Logic.terrainColorOf(null);
			}
		}

		function setTerrainColor(value) {
			terrainColor = Logic.terrainColorOf(value);
			try {
				localStorage.setItem(TERRAIN_COLOR_KEY, terrainColor);
			} catch {
				// See readTerrainColor().
			}
			renderTerrainColor();
			if (world) {
				applyTheme(world);
				world.slowAt = -Infinity;
			}
		}

		function renderTerrainColor() {
			terrainColorButtons.forEach((button) => {
				button.setAttribute('aria-checked', String(button.dataset.terrainColor === terrainColor));
			});
		}

		// --- Controls ---------------------------------------------------------------------------------------------------

		function renderControls() {
			const reason = open ? null : blockReason();
			viewButtons.forEach((button) => button.setAttribute('aria-checked', String((button.dataset.view === '3d') === open)));
			button3dEl.textContent = loading ? '3D YÜKLENİYOR' : '3D';
			button3dEl.disabled = reason !== null;
			button3dEl.title = reason ?? '3D görünüm (V)';
			cameraSwitchEl.hidden = !open;
			terrainNoteEl.hidden = !world || world.terrain.kind === 'ION';
			if (world) {
				const text = Logic.sourceText(world.terrain.kind, world.imagery.kind, world.terrain.reason);
				terrainNoteEl.textContent = "Arazi yok: irtifalar home'a göre";
				terrainNoteEl.title = `${text.terrain}. ${text.imagery}`;
				infoEl.replaceChildren(...[text.terrain, text.imagery, `Ekran kartı: ${gpu ?? 'bilinmiyor'}`,
					...(config.conflict ? [] : ['Çarpışma eşikleri alınamadı: koruma silindiri çizilmez'])].map((line) => {
					const div = document.createElement('div');
					div.textContent = line;
					return div;
				}));
			} else {
				infoEl.textContent = reason ?? 'Arazi ve görüntü kaynağı, 3D açılınca seçilir.';
			}
			renderCameraButtons();
		}

		function renderCameraButtons() {
			const titles = { free: 'Serbest kamera (C ile sırayla değişir)', follow: "Seçili İHA'yı arkasından takip et (Esc bırakır)",
				top: 'Tepeden bakış, kuzey yukarıda' };
			cameraButtons.forEach((button) => {
				const mode = button.dataset.camera;
				const reason = !open ? "Kamera yalnız 3D'de değişir"
					: (mode !== 'follow' || followable() ? null
						: hooks.selectedId() === null ? "Takip için önce İHA seçin" : "Seçili İHA'nın konumu yok");
				button.setAttribute('aria-checked', String(open && mode === cameraMode));
				button.disabled = reason !== null;
				button.title = reason ?? titles[mode];
			});
		}

		viewButtons.forEach((button) => button.addEventListener('click', () => {
			if (button.dataset.view === '2d') {
				close();
			} else {
				show();
			}
		}));
		cameraButtons.forEach((button) => button.addEventListener('click', () => setCamera(button.dataset.camera)));
		// A clicked button keeps no focus: Space would press it again instead of acknowledging an alarm.
		document.querySelector('.view-controls').addEventListener('click', (event) => {
			if (event.detail > 0) {
				document.activeElement?.closest?.('.view-controls button')?.blur();
			}
		});
		lowQualityEl.addEventListener('change', () => {
			qualityWarned = true;
			setLowQuality(lowQualityEl.checked);
		});

		terrainColorButtons.forEach((button) => button.addEventListener('click',
			() => setTerrainColor(button.dataset.terrainColor)));
		renderTerrainColor();

		guardsEl.addEventListener('change', () => {
			if (world) {
				world.slowAt = -Infinity;
			}
		});

		document.addEventListener('keydown', (event) => {
			if (Layout.isTyping(event) || event.ctrlKey || event.metaKey || event.altKey || event.repeat) {
				return;
			}
			const key = event.key.toLocaleLowerCase('en');
			if (key === 'v') {
				toggle();
			} else if (key === 'c' && open) {
				nextCamera();
			} else if (event.key === 'Escape' && open && cameraMode === 'follow') {
				setCamera('free');
			}
		});

		renderControls();

		return {
			isOpen: () => open,
			close,
			push,
			focusDrones,
			focusPlaces,
			sourceChanged,
			pickBlock,
			/** Something besides the positions changed: looked at with the next frame, not up to SLOW_MS later. */
			refresh: () => {
				if (world) {
					world.slowAt = -Infinity;
				}
			},
			/** { lat, lon, zoom } of the 3D view, and back to it; null and false while 3D is closed. */
			view: () => (open ? currentView() : null),
			showView: ({ lat, lon, zoom }) => {
				if (!open) {
					return false;
				}
				if (cameraMode === 'follow') {
					setCamera('free');
				}
				const [ground] = groundsAt(world, [{ lat, lon }]);
				const { frustum } = world.scene.camera;
				lookAt(world, at(lat, lon, ground ?? 0), { heading: 0, pitch: cameraMode === 'top' ? -90 : ENTER_PITCH,
					range: Logic.zoomToRange(zoom, lat, world.viewer.canvas.clientHeight, frustum.fovy) });
				world.dirty = true;
				return true;
			},
			/** hooks.block() may have changed. */
			refreshBlock: renderControls,
			/** The chase camera ends with Esc before the drawer closes. */
			ownsEscape: () => open && cameraMode === 'follow',
			/** What is drawn now, for the headless checks. */
			stats: () => (world === null ? { open, loading } : {
				open,
				loading,
				camera: cameraMode,
				terrain: world.terrain.kind,
				imagery: world.imagery.kind,
				lowQuality,
				fps: Logic.medianFps(world.frames),
				sky: Boolean(world.scene.skyBox || world.scene.skyAtmosphere || world.scene.sun || world.scene.moon),
				homes: [...world.drones.values()].filter((d) => d.home.show).length,
				routes: [...world.routes].map(([id, { lines, marks }]) => ({ id, lines: lines.length, points: marks.length })),
				zones: [...world.zones].map(([id, zone]) => ({ id, volumes: zone.primitives.length, lines: zone.lines.length,
					open: zone.open, label: zone.label })),
				conflicts: [...world.conflicts].map(([alarmId, { approach }]) => ({ alarmId, approach: Boolean(approach) })),
				fences: world.fence?.lines.length ?? 0,
				marks: [...world.marks].filter(([, m]) => !m.el.hidden).map(([key, m]) => ({ key, text: m.el.textContent })),
				drones: [...world.drones.values()].map((d) => ({
					guards: d.guards.map(({ radius, halfHeight, tone, fill }) => ({ radius, halfHeight, tone, filled: fill !== null })),
					impact: d.impact !== null,
					rtl: d.rtlTop?.text ?? null,
					droneId: d.droneId,
					shown: d.shown,
					occluded: d.occluded,
					distance: d.distance,
					height: d.height,
					ground: d.ground,
					homeGround: d.homeGround,
					...d.drawn,
					trailPieces: d.trail.filter((line) => line.show).length,
					modelMatrix: d.model ? Cesium.Matrix4.toArray(d.model.modelMatrix) : null,
				})),
			}),
			/** The Cesium viewer, for the headless checks to place the camera; null while there is none. */
			viewer: () => world?.viewer ?? null,
		};
	}

	return { attach };
})();
