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

import net.imglib2.realtransform.AffineTransform3D;

import bvb.core.BVBSettings;
import bvb.core.BigVolumeBrowser;
import sc.fiji.snt.SNT;
import sc.fiji.snt.util.PointInImage;

/**
 * Zooms BVB in when a path is started, and back to the view from before when it is finished or discarded (as BigTrace
 * does). The trace region ({@link BvbTraceBox#region}) then fills a part of the canvas. In between, the zoom is left to
 * the user: clicks only move the view ({@link BvbCentering}). On or off: {@link BvbSettings}. All methods run on the EDT.
 */
class BvbTracingZoom {

	/** the part of the canvas the trace region takes, so that some of its surroundings are seen too */
	private static final double CANVAS_FRACTION = .6;

	private final SNT snt;
	private final Bvb viewer;
	/** the view to go back to, null when not zoomed in */
	private AffineTransform3D overview;
	/** the view BVB is going back to now, until returningUntil */
	private AffineTransform3D returningTo;
	private long returningUntil;

	BvbTracingZoom(final SNT snt, final Bvb viewer) {
		this.snt = snt;
		this.viewer = viewer;
	}

	/** @return whether the path in progress was zoomed in on */
	boolean isZoomedIn() {
		return overview != null;
	}

	/**
	 * A path starts at a point: zooms in on it, if the settings say so.
	 *
	 * @return whether the view moves
	 */
	boolean pathStarted(final BigVolumeBrowser bvb, final PointInImage start) {
		if (!viewer.getSettings().isTraceZoom()) return false;
		// started while the view still goes back from the last path: not a view on the way
		overview = (System.currentTimeMillis() < returningUntil) ? returningTo : bvb.getView();
		bvb.zoomInOn(new double[] { start.x, start.y, start.z },
				BvbTraceBox.region(snt, start, viewer.getSettings().getTraceRegionSize()), CANVAS_FRACTION);
		return true;
	}

	/**
	 * The path was finished or discarded: goes back to the view from before.
	 *
	 * @return whether the view moves
	 */
	boolean pathEnded(final BigVolumeBrowser bvb) {
		if (overview == null) return false;
		returningTo = overview;
		overview = null;
		if (bvb == null || bvb.bvvViewer == null) return false; // closed
		returningUntil = System.currentTimeMillis() + BVBSettings.nTransformAnimationDuration;
		bvb.moveToView(returningTo);
		return true;
	}
}
