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

import java.awt.Component;

import net.imglib2.realtransform.AffineTransform3D;

import bdv.util.Affine3DHelpers;
import bvb.core.BVBSettings;
import bvb.core.BigVolumeBrowser;
import bvb.picking.ViewerProjection;
import sc.fiji.snt.SNT;
import sc.fiji.snt.util.PointInImage;
import sc.fiji.snt.viewer.AbstractBigViewer.RecenterStrategy;

/** Centers BVB's view on tracing clicks, as chosen in {@link BvbSettings}. All methods run on the EDT. */
class BvbCentering {

	/** when needed: points outside the middle part of the canvas (this fraction of its width and height) */
	private static final double MIDDLE = .5;
	/** when needed: points farther than this from the focal plane, which the view rotates about (as in SNT's BVV viewer) */
	private static final double DEPTH_VOXELS = 15;

	private final Bvb viewer;
	private final BvbTracingZoom zoom;
	private long movingUntil;

	BvbCentering(final SNT snt, final Bvb viewer) {
		this.viewer = viewer;
		this.zoom = new BvbTracingZoom(snt, viewer);
	}

	/** @return whether the view is still moving to the last click */
	boolean isMoving() {
		return System.currentTimeMillis() < movingUntil;
	}

	/** a tracing click landed on a point: centers the view on it, if the settings say so */
	void clicked(final BigVolumeBrowser bvb, final PointInImage point) {
		RecenterStrategy strategy = viewer.getSettings().getRecenter();
		if (strategy == RecenterStrategy.NEVER) {
			if (!zoom.isZoomedIn()) return;
			strategy = RecenterStrategy.ADAPTIVE; // the path would soon leave the zoomed view
		}
		final double[] world = { point.x, point.y, point.z };
		if (strategy == RecenterStrategy.ADAPTIVE && !isNeeded(bvb, world)) return;
		moving();
		bvb.centerViewOn(world);
	}

	/** a path starts at a point: zooms in on it, or treats it as any other click */
	void pathStarted(final BigVolumeBrowser bvb, final PointInImage start) {
		if (zoom.pathStarted(bvb, start)) moving();
		else clicked(bvb, start);
	}

	/** the path in progress was finished or discarded */
	void pathEnded(final BigVolumeBrowser bvb) {
		if (zoom.pathEnded(bvb)) moving();
	}

	private void moving() {
		movingUntil = System.currentTimeMillis() + BVBSettings.nTransformAnimationDuration;
	}

	private boolean isNeeded(final BigVolumeBrowser bvb, final double[] world) {
		final double[] screen = new double[3];
		new ViewerProjection(bvb).project(world, screen);
		final Component canvas = bvb.bvvViewer.getDisplay().getComponent();
		if (isOffMiddle(screen[0], canvas.getWidth()) || isOffMiddle(screen[1], canvas.getHeight())) return true;
		final AffineTransform3D view = new AffineTransform3D();
		bvb.bvvViewer.state().getViewerTransform(view);
		final double[] inView = new double[3];
		view.apply(world, inView);
		return Math.abs(inView[2]) / Affine3DHelpers.extractScale(view, 0) > DEPTH_VOXELS * viewer.voxelSize();
	}

	private static boolean isOffMiddle(final double position, final double size) {
		return Math.abs(position - size / 2) > MIDDLE * size / 2;
	}
}
