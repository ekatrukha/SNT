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

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import sc.fiji.snt.viewer.AbstractBigViewer.RecenterStrategy;

/** The settings of SNT's card in BVB. Stays open while tracing, and changes show at once. */
class BvbSettingsDialog extends JDialog {

	private static final long serialVersionUID = 1L;

	private static final String TUBES = "Tubes", LINES = "Lines";

	private final Bvb viewer;
	private final BvbSettings settings;
	private final JComboBox<String> pathStyle;
	private final JLabel pathSizeLabel = new JLabel();
	private final JSpinner pathSize, spotRadius;
	private final JCheckBox usePathRadii;
	private final JComboBox<RecenterStrategy> recenter;
	private final JCheckBox traceBox, traceZoom;
	private final JSpinner traceRegion;

	/**
	 * @param owner  BVB's window
	 * @param viewer the viewer to apply changes to
	 */
	BvbSettingsDialog(final Frame owner, final Bvb viewer) {
		super(owner, "SNT Settings", false);
		this.viewer = viewer;
		this.settings = viewer.getSettings();
		pathStyle = new JComboBox<>(new String[] { TUBES, LINES });
		pathStyle.setSelectedItem(settings.isLines() ? LINES : TUBES);
		pathStyle.setToolTipText("<html>How paths are drawn, now and later:"
				+ "<br>&nbsp;&nbsp;<b>Tubes</b>: In 3D, thicker when zoomed in"
				+ "<br>&nbsp;&nbsp;<b>Lines</b>: As wide on the screen at any zoom, lighter for large reconstructions.<br>"
				+ "&nbsp;&nbsp;Inside bright, thick structures the image hides them, except while tracing</html>");
		pathSize = sizeSpinner(settings.getPathSize(), "<html><b>Tubes</b>: Radius of paths without radii (e.g., traced ones), in voxels<br>"
				+ "<b>Lines</b>: Width in pixels on the screen, the same at any zoom<br>"
				+ "Applies to all paths shown, now and later");
		usePathRadii = new JCheckBox("Use the radii of paths that have them", settings.isUsePathRadii());
		usePathRadii.setToolTipText("If off, all paths are drawn with the radius above");
		spotRadius = sizeSpinner(settings.getSpotRadius(), "Radius of the spots at tracing clicks, in voxels");
		recenter = new JComboBox<>(RecenterStrategy.values());
		recenter.setSelectedItem(settings.getRecenter());
		recenter.setRenderer(new RecenterRenderer());
		recenter.setToolTipText("<html>When a <i>tracing</i> click moves the view to the clicked point (zoom and rotation stay):"
				+ "<br>&nbsp;&nbsp;<b>Never</b>: Keep the current view as-is"
				+ "<br>&nbsp;&nbsp;<b>When Needed</b>: Only if the point is near the border of the view, or far in front of<br>"
				+ "&nbsp;&nbsp;or behind the point the view rotates about"
				+ "<br>&nbsp;&nbsp;<b>Every Click</b>: Always</html>");
		traceBox = new JCheckBox("Clip the image to it while tracing", settings.isTraceBox());
		traceBox.setToolTipText("<html>While tracing, show the image only in this region around the last node of the path.<br>"
				+ "Clipping set in BVB's Clipping card comes back when the path is finished or discarded");
		traceRegion = new JSpinner(new SpinnerNumberModel(Math.clamp(settings.getTraceRegionSize(), 10, 10000), 10, 10000, 10));
		traceRegion.setEditor(new JSpinner.NumberEditor(traceRegion, "0"));
		traceRegion.setToolTipText("<html>Size of the region around the last node of the path in progress, in voxels along each axis.<br>"
				+ "Used by the two options below");
		traceZoom = new JCheckBox("Zoom to it when a path starts", settings.isTraceZoom());
		traceZoom.setToolTipText("<html>Zoom in on the first click of a path (if not closer already), and go back to the view<br>"
				+ "from before when the path is finished or discarded. In between, <i>Never</i> centering<br>"
				+ "acts as <i>When Needed</i>, so that the path stays in view");
		showPathSize();
		listen();
		add(form(), BorderLayout.CENTER);
		add(buttons(), BorderLayout.SOUTH);
		pack();
		setResizable(false);
		setLocationRelativeTo(owner);
	}

	private void listen() {
		pathStyle.addActionListener(e -> applyPathStyle());
		pathSize.addChangeListener(e -> viewer.setPathSize((Double) pathSize.getValue()));
		usePathRadii.addActionListener(e -> viewer.setUsePathRadii(usePathRadii.isSelected()));
		spotRadius.addChangeListener(e -> viewer.setSpotRadiusVoxels((Double) spotRadius.getValue()));
		traceBox.addItemListener(e -> applyTraceBox());
		traceZoom.addItemListener(e -> settings.setTraceZoom(traceZoom.isSelected()));
		traceRegion.addChangeListener(e -> applyTraceBox());
		recenter.addActionListener(e -> settings.setRecenter((RecenterStrategy) recenter.getSelectedItem()));
	}

	private void applyPathStyle() {
		viewer.setLines(isLines());
		showPathSize();
	}

	private boolean isLines() {
		return LINES.equals(pathStyle.getSelectedItem());
	}

	/** the same number is the radius of tubes and the width of lines, which have no radii of their own */
	private void showPathSize() {
		pathSizeLabel.setText(isLines() ? "Line width (pixels):" : "Path radius (voxels):");
		usePathRadii.setEnabled(!isLines());
	}

	private void applyTraceBox() {
		viewer.setTraceBox(traceBox.isSelected(), (Integer) traceRegion.getValue());
	}

	private static JSpinner sizeSpinner(final double value, final String tip) {
		final JSpinner spinner = new JSpinner(new SpinnerNumberModel(Math.clamp(value, .1, 100), .1, 100, .5));
		spinner.setEditor(new JSpinner.NumberEditor(spinner, "0.0"));
		spinner.setToolTipText(tip);
		return spinner;
	}

	private JComponent form() {
		final JPanel form = new JPanel(new GridBagLayout());
		form.setBorder(BorderFactory.createEmptyBorder(10, 10, 0, 10));
		addRow(form, 0, new JLabel("Draw paths as:"), pathStyle);
		addRow(form, 1, pathSizeLabel, pathSize);
		addRow(form, 2, null, usePathRadii);
		addRow(form, 3, new JLabel("Click spot radius (voxels):"), spotRadius);
		addRow(form, 4, new JLabel("Center view on click:"), recenter);
		addRow(form, 5, new JLabel("Trace region (voxels):"), traceRegion);
		addRow(form, 6, null, traceBox);
		addRow(form, 7, null, traceZoom);
		return form;
	}

	/** a label and its control, or a control over the whole row */
	private static void addRow(final JPanel form, final int row, final JComponent label, final JComponent control) {
		final GridBagConstraints c = new GridBagConstraints();
		c.gridy = row;
		c.insets = new Insets(3, 3, 3, 3);
		c.anchor = GridBagConstraints.LINE_START;
		c.fill = GridBagConstraints.HORIZONTAL;
		if (label == null) c.gridwidth = 2;
		else form.add(label, c);
		c.gridx = (label == null) ? 0 : 1;
		c.weightx = 1;
		form.add(control, c);
	}

	private JComponent buttons() {
		final JButton defaults = new JButton("Defaults");
		defaults.addActionListener(e -> restoreDefaults());
		final JButton close = new JButton("Close");
		close.addActionListener(e -> dispose());
		final JPanel row = new JPanel(new FlowLayout(FlowLayout.TRAILING));
		row.add(defaults);
		row.add(close);
		return row;
	}

	private void restoreDefaults() {
		pathStyle.setSelectedItem(BvbSettings.DEFAULT_LINES ? LINES : TUBES);
		pathSize.setValue(BvbSettings.DEFAULT_PATH_SIZE);
		spotRadius.setValue(BvbSettings.DEFAULT_SPOT_RADIUS);
		if (!usePathRadii.isSelected()) usePathRadii.doClick(); // enabled: the paths are tubes again
		traceBox.setSelected(BvbSettings.DEFAULT_TRACE_BOX);
		traceZoom.setSelected(BvbSettings.DEFAULT_TRACE_ZOOM);
		traceRegion.setValue(BvbSettings.DEFAULT_TRACE_REGION);
		recenter.setSelectedItem(BvbSettings.DEFAULT_RECENTER);
	}

	/** the names SNT's BVV viewer uses for the choices */
	private static class RecenterRenderer extends DefaultListCellRenderer {

		private static final long serialVersionUID = 1L;

		@Override
		public Component getListCellRendererComponent(final JList<?> list, final Object value, final int index,
				final boolean selected, final boolean focused) {
			final String label = switch ((RecenterStrategy) value) {
				case NEVER -> "Never";
				case ADAPTIVE -> "When Needed";
				case ALWAYS -> "Every Click";
			};
			return super.getListCellRendererComponent(list, label, index, selected, focused);
		}
	}
}
