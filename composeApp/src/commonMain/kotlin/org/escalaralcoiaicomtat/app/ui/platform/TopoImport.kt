package org.escalaralcoiaicomtat.app.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.escalaralcoiaicomtat.app.data.Sector

/**
 * Button to import the route drawing (topo) of [sector] from an Illustrator file. Topos are only imported from the
 * desktop app, so other platforms show nothing.
 */
@Composable
expect fun TopoImportButton(sector: Sector, enabled: Boolean, modifier: Modifier = Modifier)
