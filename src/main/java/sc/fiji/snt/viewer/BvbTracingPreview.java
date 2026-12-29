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

import java.awt.Color;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import bvb.core.BigVolumeBrowser;
import bvb.shapes.SkeletonData;
import bvb.shapes.SkeletonShape;
import sc.fiji.snt.Path;
import sc.fiji.snt.util.PointInImage;

/**
 * What {@link BvbTracer} draws in BVB while tracing: the path in progress as a thin tube or a line, and a spot at the
 * point it goes on from and at the click being traced now. Both are transient skeletons (drawn on top, not listed, not saved).
 * All methods run on the EDT.
 */
class BvbTracingPreview {

	private static final int ARGB = new Color(0, 255, 255).getRGB();
	/** in voxels. The tube is thin, so that the structure it follows can be seen */
	private static final double PATH_RADIUS = 1;
	/** more than BVB's default, so that the spots look round */
	private static final int TUBE_SIDES = 20;

	private final Bvb viewer;
	private SkeletonShape path;
	private SkeletonShape spots;

	BvbTracingPreview(final Bvb viewer) {
		this.viewer = viewer;
	}

	/**
	 * Shows the tracing state, replacing what was shown before.
	 *
	 * @param bvb    where to draw
	 * @param traced the segments traced so far, or null
	 * @param end    the point the path goes on from, or null without a path in progress
	 * @param target the click a segment is being traced to, or null
	 */
	void show(final BigVolumeBrowser bvb, final Path traced, final PointInImage end, final PointInImage target) {
		path = update(bvb, path, pathData(traced), PATH_RADIUS);
		if (path != null) { // tubes or lines, as the finished paths
			viewer.applyPathStyle(path);
			viewer.applyLineWidth(path);
		}
		spots = update(bvb, spots, spotData(end, target), viewer.getSettings().getSpotRadius());
	}

	/** forgets what was drawn (BVB was closed) */
	void reset() {
		path = null;
		spots = null;
	}

	/** @param voxels the radius to draw with */
	private SkeletonShape update(final BigVolumeBrowser bvb, final SkeletonShape shown, final SkeletonData data,
			final double voxels) {
		final double voxelSize = viewer.voxelSize();
		final double radius = Double.isNaN(voxelSize) ? voxels : voxels * voxelSize;
		if (data.isEmpty()) {
			if (shown != null) bvb.removeSkeleton(shown);
			return null;
		}
		if (shown != null) {
			if (shown.getDefaultRadius() != radius) shown.setDefaultRadius(radius);
			bvb.replaceSkeleton(shown, data);
			return shown;
		}
		final SkeletonShape shape = bvb.addTransientSkeleton(data);
		// a fixed radius: traced segments have no radii, and BVB's automatic radius (half the node spacing) makes a
		// long manual segment a fat tube
		shape.setUseRadii(false);
		shape.setDefaultRadius(radius);
		shape.setTubeSides(TUBE_SIDES);
		return shape;
	}

	private static SkeletonData pathData(final Path traced) {
		if (traced == null || traced.size() == 0) return new SkeletonData();
		final SkeletonData data = Bvb.toSkeletonData(Collections.singletonList(traced));
		final Map<Integer, int[]> colors = new HashMap<>();
		for (final SkeletonData.Branch branch : data.branches()) colors.put(branch.getId(), new int[] { ARGB });
		return data.withBranchColors(colors);
	}

	/** a branch of one node is drawn as a sphere */
	private static SkeletonData spotData(final PointInImage... points) {
		final SkeletonData data = new SkeletonData();
		for (int i = 0; i < points.length; i++) {
			final PointInImage p = points[i];
			if (p != null)
				data.addBranch(i, new double[] { p.x, p.y, p.z }, null, ARGB, SkeletonData.NO_PARENT, 0, SkeletonData.TYPE_UNDEFINED);
		}
		return data;
	}
}
