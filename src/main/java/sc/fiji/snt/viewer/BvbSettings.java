/*-
 * #%L
 * Fiji distribution of ImageJ for the life sciences.
 * %%
 * Copyright (C) 2010 - 2026 Fiji developers.
 * %%
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public
 * License along with this program.  If not, see
 * <http://www.gnu.org/licenses/gpl-3.0.html>.
 * #L%
 */

package sc.fiji.snt.viewer;

import sc.fiji.snt.SNTPrefs;
import sc.fiji.snt.viewer.AbstractBigViewer.RecenterStrategy;

/**
 * The settings of SNT's card in BVB ({@link BvbSettingsDialog}), remembered between sessions. Sizes are in voxels, so
 * that they suit any image (radii: of the smallest voxel size). Only the width of lines is in pixels.
 */
class BvbSettings {

	static final double DEFAULT_PATH_SIZE = 3, DEFAULT_SPOT_RADIUS = 3;
	static final int DEFAULT_TRACE_REGION = 100;
	static final RecenterStrategy DEFAULT_RECENTER = RecenterStrategy.ADAPTIVE;
	static final boolean DEFAULT_TRACE_BOX = true, DEFAULT_TRACE_ZOOM = true;
	static final boolean DEFAULT_LINES = false;

	private static final String PATH_SIZE = "bvb.pathRadius", USE_PATH_RADII = "bvb.usePathRadii",
			SPOT_RADIUS = "bvb.spotRadius", RECENTER = "bvb.recenter", TRACE_BOX = "bvb.traceBox",
			TRACE_REGION = "bvb.traceBoxSize", TRACE_ZOOM = "bvb.traceZoom", LINES = "bvb.lines";

	private boolean lines = DEFAULT_LINES;
	private double pathSize = DEFAULT_PATH_SIZE;
	private double spotRadius = DEFAULT_SPOT_RADIUS;
	private boolean usePathRadii = true;
	private RecenterStrategy recenter = DEFAULT_RECENTER;
	private boolean traceBox = DEFAULT_TRACE_BOX, traceZoom = DEFAULT_TRACE_ZOOM;
	private int traceRegionSize = DEFAULT_TRACE_REGION;

	/** @return the settings of the last session */
	static BvbSettings load() {
		final BvbSettings s = new BvbSettings();
		s.lines = SNTPrefs.getBoolean(Bvb.class, LINES, DEFAULT_LINES);
		s.pathSize = size(PATH_SIZE, DEFAULT_PATH_SIZE);
		s.spotRadius = size(SPOT_RADIUS, DEFAULT_SPOT_RADIUS);
		s.usePathRadii = SNTPrefs.getBoolean(Bvb.class, USE_PATH_RADII, true);
		s.traceBox = SNTPrefs.getBoolean(Bvb.class, TRACE_BOX, DEFAULT_TRACE_BOX);
		s.traceZoom = SNTPrefs.getBoolean(Bvb.class, TRACE_ZOOM, DEFAULT_TRACE_ZOOM);
		s.traceRegionSize = (int) size(TRACE_REGION, DEFAULT_TRACE_REGION);
		try {
			s.recenter = RecenterStrategy.valueOf(SNTPrefs.get(Bvb.class, RECENTER, DEFAULT_RECENTER.name()));
		} catch (final IllegalArgumentException ignored) {
			// not one of the choices: the default
		}
		return s;
	}

	private static double size(final String key, final double defaultValue) {
		try {
			final double r = Double.parseDouble(SNTPrefs.get(Bvb.class, key, "" + defaultValue));
			return (r > 0 && Double.isFinite(r)) ? r : defaultValue;
		} catch (final NumberFormatException ignored) {
			return defaultValue;
		}
	}

	/** @return whether paths are drawn as lines (all of the same width on the screen) instead of tubes */
	boolean isLines() {
		return lines;
	}

	void setLines(final boolean asLines) {
		lines = asLines;
		SNTPrefs.put(Bvb.class, LINES, asLines);
	}

	/**
	 * @return how thick paths are drawn. Tubes: the radius in voxels of paths without radii, or of all paths if
	 *         {@link #isUsePathRadii()} is off; lines: the width in pixels on the screen
	 */
	double getPathSize() {
		return pathSize;
	}

	void setPathSize(final double size) {
		pathSize = size;
		SNTPrefs.put(Bvb.class, PATH_SIZE, "" + size);
	}

	/** @return whether paths that have radii are drawn with them */
	boolean isUsePathRadii() {
		return usePathRadii;
	}

	void setUsePathRadii(final boolean use) {
		usePathRadii = use;
		SNTPrefs.put(Bvb.class, USE_PATH_RADII, use);
	}

	/** @return the radius of the spots at tracing clicks */
	double getSpotRadius() {
		return spotRadius;
	}

	void setSpotRadius(final double voxels) {
		spotRadius = voxels;
		SNTPrefs.put(Bvb.class, SPOT_RADIUS, "" + voxels);
	}

	/** @return when a tracing click centers the view */
	RecenterStrategy getRecenter() {
		return recenter;
	}

	void setRecenter(final RecenterStrategy strategy) {
		recenter = strategy;
		SNTPrefs.put(Bvb.class, RECENTER, strategy.name());
	}

	/** @return whether the view zooms in on the trace region when a path is started ({@link BvbTracingZoom}) */
	boolean isTraceZoom() {
		return traceZoom;
	}

	void setTraceZoom(final boolean zoom) {
		traceZoom = zoom;
		SNTPrefs.put(Bvb.class, TRACE_ZOOM, zoom);
	}

	/** @return whether the image is clipped to a box around the last node while tracing ({@link BvbTraceBox}) */
	boolean isTraceBox() {
		return traceBox;
	}

	void setTraceBox(final boolean show) {
		traceBox = show;
		SNTPrefs.put(Bvb.class, TRACE_BOX, show);
	}

	/** @return the size of the region around the last node to clip to or to zoom in on, in voxels along each axis */
	int getTraceRegionSize() {
		return traceRegionSize;
	}

	void setTraceRegionSize(final int voxels) {
		traceRegionSize = voxels;
		SNTPrefs.put(Bvb.class, TRACE_REGION, "" + voxels);
	}
}
