/*
 * fork: úvodní obrazovka asistenta bez linphone.org účtů.
 * Nabízí jen QR provisioning (doporučená cesta — QR generuje brána)
 * a ruční zadání údajů. Původní LandingFragment zůstává v projektu, ale
 * z navigace na něj nevede cesta.
 */
package org.linphone.twentyone.assistant

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import org.linphone.R

class TwentyOneLandingFragment : Fragment() {

    // oprávnění Místní síť se vyžádá před otevřením skeneru, ne přes kameru
    private val localNetPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        org.linphone.core.tools.Log.i("[Landing] ACCESS_LOCAL_NETWORK granted [$granted]")
        if (!granted) {
            // Pokračuje se i bez něj: QR na dálku ho nepotřebuje. U QR
            // z domácí sítě řekne stažení, co zapnout (P21-E10).
            org.linphone.twentyone.TwentyOneDiag.log(
                "P21-E11", "žádost o Místní síť %s".format(
                    org.linphone.twentyone.TwentyOneDiag.deniedHow(askedAt)))
        }
        if (isAdded) openScanner()
    }

    private var askedAt = 0L

    private fun openScanner() {
        findNavController().navigate(R.id.action_twentyOneLanding_to_qrCodeScanner)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.twentyone_landing_fragment, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        view.findViewById<Button>(R.id.twentyone_scan_qr).setOnClickListener {
            if (org.linphone.compatibility.Compatibility
                    .isAccessLocalNetworkPermissionGranted(requireContext())
            ) {
                openScanner()
            } else {
                askedAt = android.os.SystemClock.elapsedRealtime()
                localNetPermission.launch(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
        }
        // bez účtu jinak ke Konexi a Diagnostice nevede žádná cesta
        view.findViewById<Button>(R.id.twentyone_connections).setOnClickListener {
            startActivity(
                android.content.Intent(requireContext(), org.linphone.ui.main.MainActivity::class.java)
                    .putExtra(org.linphone.ui.main.MainActivity.EXTRA_OPEN_CONNECTIONS, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
            requireActivity().finish()
        }
        view.findViewById<Button>(R.id.twentyone_manual).setOnClickListener {
            findNavController().navigate(R.id.action_twentyOneLanding_to_thirdPartySipAccountLogin)
        }
    }
}
