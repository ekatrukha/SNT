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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import sc.fiji.snt.BookmarkManager;
import sc.fiji.snt.util.SNTPoint;

/**
 * The annotations of the BVB stream viewer ({@link BvbStreamViewer#annotations()}): SNT's bookmarks, seeds and other
 * markers, drawn by BVB as spheres in 3D. Each owner (e.g. the Bookmark Manager, the seed overlay) gets its own spot
 * layer in BVB's data panel, named after it.
 * <p>
 * Radii are in world (calibrated) units, as BVB's spots are; 0 means BVB's default marker radius. Picking a marker by
 * its screen position ({@link #hitTest}) is not available: it returns -1.
 * </p>
 */
class BvbAnnotations implements AbstractBigViewer.AnnotationOverlay {

	/** owner of the annotations added without one */
	private static final Object NO_OWNER = "SNT annotations";

	private final Bvb bvb;
	private final Map<Object, Layer> layers = new LinkedHashMap<>();
	private volatile boolean visible = true;

	/** The points of one owner, as BVB draws them. */
	private static class Layer {
		final List<SNTPoint> points = new ArrayList<>();
		final List<Float> radii = new ArrayList<>();
		final List<Color> colors = new ArrayList<>();
	}

	BvbAnnotations(final Bvb bvb) {
		this.bvb = bvb;
	}

	@Override
	public void addAnnotation(final SNTPoint p, final float radius, final Color color) {
		addAnnotation(NO_OWNER, p, radius, color);
	}

	@Override
	public void addAnnotation(final Object owner, final SNTPoint p, final float radius, final Color color) {
		synchronized (layers) {
			final Layer layer = layers.computeIfAbsent(owner, k -> new Layer());
			layer.points.add(p);
			layer.radii.add(radius);
			layer.colors.add(color);
		}
		draw(owner);
	}

	@Override
	public void replaceAll(final List<SNTPoint> points, final List<Float> sizes, final List<Color> colors) {
		replaceAll(NO_OWNER, points, sizes, colors);
	}

	@Override
	public void replaceAll(final Object owner, final List<SNTPoint> points, final List<Float> sizes,
			final List<Color> colors) {
		final Layer layer = new Layer();
		layer.points.addAll(points);
		layer.radii.addAll(sizes);
		layer.colors.addAll(colors);
		synchronized (layers) {
			layers.put(owner, layer);
		}
		draw(owner);
	}

	@Override
	public void clear() {
		final List<Object> owners;
		synchronized (layers) {
			owners = new ArrayList<>(layers.keySet());
			layers.clear();
		}
		owners.forEach(this::draw);
	}

	@Override
	public void clear(final Object owner) {
		synchronized (layers) {
			layers.remove(owner);
		}
		draw(owner);
	}

	@Override
	public int getCount() {
		synchronized (layers) {
			return layers.values().stream().mapToInt(l -> l.points.size()).sum();
		}
	}

	@Override
	public boolean isVisible() {
		return visible;
	}

	@Override
	public void setVisible(final boolean visible) {
		this.visible = visible;
		updateScene();
	}

	@Override
	public void updateScene() {
		final List<Object> owners;
		synchronized (layers) {
			owners = new ArrayList<>(layers.keySet());
		}
		owners.forEach(this::draw);
	}

	/** (Re)draws the layer of an owner in BVB, or removes it if it is empty or hidden. */
	private void draw(final Object owner) {
		if (!bvb.isOpen()) return;
		final String name = layerName(owner);
		if (owner == BookmarkManager.class && bvb.getSNT() != null && visible) {
			// Bvb draws SNT's bookmarks itself (each at its frame, in time-lapse data)
			bvb.syncBookmarks();
			return;
		}
		final Layer copy = new Layer();
		synchronized (layers) {
			final Layer layer = layers.get(owner);
			if (layer != null) {
				copy.points.addAll(layer.points);
				copy.radii.addAll(layer.radii);
				copy.colors.addAll(layer.colors);
			}
		}
		if (!visible || copy.points.isEmpty()) bvb.removeAnnotations(name);
		else bvb.setAnnotations(name, copy.points, copy.radii, copy.colors, null);
	}

	/** @return the name of an owner's spot layer in BVB's data panel */
	static String layerName(final Object owner) {
		if (owner == BookmarkManager.class) return Bvb.BOOKMARKS_LAYER;
		if (owner instanceof Class<?> c) return "SNT " + c.getSimpleName();
		return String.valueOf(owner);
	}
}
