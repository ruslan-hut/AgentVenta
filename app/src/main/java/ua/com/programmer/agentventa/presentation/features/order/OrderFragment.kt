package ua.com.programmer.agentventa.presentation.features.order

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.FileProvider
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.findNavController
import androidx.navigation.fragment.navArgs
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import ua.com.programmer.agentventa.databinding.ModelActivityOrderBinding
import ua.com.programmer.agentventa.extensions.fileExtension
import ua.com.programmer.agentventa.presentation.features.fiscal.FiscalViewModel
import ua.com.programmer.agentventa.presentation.features.fiscal.OperationResult
import ua.com.programmer.agentventa.infrastructure.printer.PrinterViewModel
import ua.com.programmer.agentventa.presentation.common.viewmodel.SharedViewModel
import ua.com.programmer.agentventa.utility.Constants

@AndroidEntryPoint
class OrderFragment: Fragment(), MenuProvider {

    private val viewModel: OrderViewModel by activityViewModels()
    private val sharedModel: SharedViewModel by activityViewModels()
    private val fiscalModel: FiscalViewModel by activityViewModels()
    private val printerModel: PrinterViewModel by activityViewModels()
    private val navigationArgs: OrderFragmentArgs by navArgs()
    private var _binding: ModelActivityOrderBinding? = null
    private val binding get() = _binding
    private var pendingReceiptChecked = false
    private var screenToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.setCurrentDocument(navigationArgs.orderGuid)
        viewModel.setNavigatePage(-1)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        _binding = ModelActivityOrderBinding.inflate(layoutInflater)
        binding?.lifecycleOwner = viewLifecycleOwner
        binding?.viewModel = viewModel

        val menuHost : MenuHost = requireActivity()
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)

        checkPrinterPermissionGranted()

        return binding?.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        screenToken = sharedModel.attachDocumentScreen()

        val adapter = OrderViewPagerAdapter(this)

        binding?.apply {
            container.adapter = adapter
            TabLayoutMediator(orderTabs, container) { tab, position ->
                when (position) {
                    1 -> tab.text = getString(R.string.title_content)
                    2 -> tab.text = getString(R.string.title_previous)
                    else -> tab.text = getString(R.string.title_attributes)
                }
            }.attach()
        }

        val onMenuAction = { itemId: Int ->
            when (itemId) {
                R.id.action_add_product -> openProductList()
                R.id.action_save -> saveDocument()
            }
        }
        binding?.orderBottomMenu?.setOnItemSelectedListener { item ->
            onMenuAction(item.itemId)
            true
        }
        binding?.orderBottomMenu?.setOnItemReselectedListener { item ->
            onMenuAction(item.itemId)
        }

        viewModel.document.observe(this.viewLifecycleOwner) {order ->
            var title = getString(R.string.order)

            title += " ${order.number}"
            val guid: String = order.guid
            val isProcessed: Boolean = order.isProcessed > 0

            (activity as AppCompatActivity).supportActionBar?.title = title

            sharedModel.setDocumentGuid(
                Constants.DOCUMENT_ORDER, guid, order.companyGuid, order.storeGuid, order.clientGuid ?: ""
            )
            if (order.priceType.isNotBlank()) {
                sharedModel.setPriceByCode(order.priceType)
            }

            showFiscalState(order)
            binding?.orderBottomMenu?.visibility =
                if (isProcessed || order.fiscalState == OrderFiscalState.FAILED) View.GONE else View.VISIBLE
            checkPendingReceipt(order)

            // will run once if document has GUID an client is not already set
            viewModel.setClient(navigationArgs.clientGuid, sharedModel.options.setClientPrice)
        }
        viewModel.selectedPriceType.observe(this.viewLifecycleOwner) {
            sharedModel.setPrice(it)
        }
        sharedModel.selectClientAction = { client, popUp ->
            viewModel.onClientClick(client, sharedModel.options.setClientPrice, popUp)
        }
        sharedModel.selectProductAction = { product, popUp ->
            viewModel.onProductClick(product, popUp)
        }

        viewModel.navigateToPage.observe(this.viewLifecycleOwner) {
            if (it >= 0) binding?.container?.setCurrentItem(it, false)
        }
        viewModel.saveResult.observe(this.viewLifecycleOwner) {
            it ?: return@observe
            if (it) {
                if (viewModel.isFiscal()) {
                    receiptPreview()
                } else {
                    view.findNavController().popBackStack()
                }
            } else {
                saveInProgress(false)
                AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.error))
                    .setMessage(getString(R.string.data_not_saved))
                    .setPositiveButton(getString(R.string.OK), null)
                    .show()
            }
        }

        fiscalModel.operationResult.observe(viewLifecycleOwner) {
            onFiscalServiceResult(it)
        }

        printerModel.status.observe(viewLifecycleOwner) {
            showPrinterState(it)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                sharedModel.barcodeFlow.collect { code ->
                    viewModel.onBarcodeRead(code) {
                        Toast.makeText(requireContext(), getString(R.string.error_product_not_found), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        sharedModel.sharedParams.observe(this.viewLifecycleOwner) {
            viewModel.setSharedParameters(it.ignoreBarcodeReads)
        }

    }

    fun saveDocument() {
        viewLifecycleOwner.lifecycleScope.launch {
            // check if document is ready to process
            if (notReadyToProcess()) return@launch
            // check if fiscal service is ready if document is fiscal
            if (viewModel.isFiscal() && fiscalServiceNotReady()) return@launch
            // update ui elements and show progress bar
            saveInProgress(true)
            // prepare document to save - and process
            viewModel.prepareToSave {
                fiscalModel.createReceipt(it)
            }
        }
    }

    private fun showFiscalState(order: Order) {
        val message = when (order.fiscalState) {
            OrderFiscalState.PENDING -> R.string.fiscal_state_pending
            OrderFiscalState.FAILED -> R.string.fiscal_state_failed
            else -> null
        }
        binding?.fiscalStatus?.apply {
            visibility = if (message != null) View.VISIBLE else View.GONE
            if (message != null) setText(message)
        }
        binding?.orderBottomMenu?.menu?.findItem(R.id.action_add_product)?.isVisible =
            order.fiscalState == OrderFiscalState.NONE
    }

    // An order opened with an unknown outcome tries to learn it right away, once per
    // screen. Without a cashier session the banner stays and Save is the way to retry.
    private fun checkPendingReceipt(order: Order) {
        if (order.fiscalState != OrderFiscalState.PENDING || pendingReceiptChecked) return
        if (!fiscalModel.canCheckReceipt()) return
        pendingReceiptChecked = true
        fiscalModel.checkReceipt(order.guid)
    }

    fun openProductList() {
        val orderGuid = viewModel.getGuid()
        if (orderGuid.isEmpty() || viewModel.isNotEditable()) return
        viewModel.setNavigatePage(1)
        val action = OrderFragmentDirections.actionOrderFragmentToProductListFragment(
            groupGuid = "",
            modeSelect = true
        )
        view?.findNavController()?.navigate(action)
    }

    private fun openClientList() {
        val action = OrderFragmentDirections.actionOrderFragmentToClientListFragment(
            modeSelect = true,
        )
        view?.findNavController()?.navigate(action)
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.menu_order, menu)
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        when (menuItem.itemId) {
            R.id.print -> printDocument()
            R.id.copy_previous -> {
                if (viewModel.isNotEditable()) return false
                AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.warning))
                    .setMessage(getString(R.string.warn_order_content))
                    .setPositiveButton(getString(R.string.OK)) { _, _ ->
                        viewModel.copyPrevious { success ->
                            if (success) {
                                Toast.makeText(requireContext(), getString(R.string.data_copied), Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(requireContext(), getString(R.string.no_previous_document), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }
            R.id.edit_order -> {
                if (viewModel.isFiscal()) return false
                viewModel.enableEdit()
            }
            R.id.update_location -> {
                if (viewModel.isNotEditable()) return false
                viewModel.updateLocation {
                    Toast.makeText(requireContext(), getString(R.string.title_location_updates), Toast.LENGTH_SHORT).show()
                }
            }
            R.id.view_fiscal_receipt -> {
                if (!viewModel.isFiscal()) return false
                receiptPreview()
            }
            R.id.delete_order -> {
                // A refused receipt registered nothing, and with its payment type locked
                // this is the only way to clear the order off the list.
                if (viewModel.isFiscal() && !viewModel.isFiscalFailed()) return false
                AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.delete_data))
                    .setMessage(getString(R.string.text_erase_data))
                    .setPositiveButton(getString(R.string.delete_order)) { _, _ ->
                        viewModel.deleteDocument()
                        view?.findNavController()?.popBackStack()
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }
            else -> return false
        }
        return true
    }

    private fun printDocument() {
        val guid = viewModel.getGuid()

        // Path 1: Fiscal orders with Bluetooth - use fiscal service (unchanged)
        if (viewModel.isFiscal() && printerModel.useInFiscalService()) {
            if (fiscalServiceNotReady()) return
            fiscalModel.getReceiptText(guid)
            return
        }

        // Check if document can be printed
        if (!viewModel.canPrint()) {
            AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.warning))
                .setMessage(getString(R.string.error_cannot_print))
                .setPositiveButton(getString(R.string.OK), null)
                .show()
            return
        }

        val bluetoothReady = printerModel.isBluetoothPrintReady()
        val webhookEnabled = viewModel.isWebhookPrintEnabled()

        // If both options available, show dialog
        if (bluetoothReady && webhookEnabled) {
            showPrintMethodDialog()
            return
        }

        // Path 2: Bluetooth printing with local text generation
        if (bluetoothReady) {
            printViaBluetooth()
            return
        }

        // Path 3: Webhook printing
        if (webhookEnabled) {
            printViaWebhook()
            return
        }

        // Path 4: Fallback to server PDF (legacy)
        if (sharedModel.options.printingEnabled) {
            sharedModel.callPrintDocument(guid) { success ->
                if (!success) {
                    Toast.makeText(requireContext(), getString(R.string.error_while_print), Toast.LENGTH_SHORT).show()
                    return@callPrintDocument
                }
                openFile("$guid.pdf")
            }
        } else {
            Toast.makeText(requireContext(), getString(R.string.error_printing_not_available), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPrintMethodDialog() {
        val options = arrayOf(
            getString(R.string.print_method_bluetooth),
            getString(R.string.print_method_webhook)
        )

        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.print_method_dialog_title))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> printViaBluetooth()
                    1 -> printViaWebhook()
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun printViaBluetooth() {
        val cacheDir = sharedModel.cacheDir
        if (cacheDir == null) {
            Toast.makeText(requireContext(), getString(R.string.error_while_print), Toast.LENGTH_SHORT).show()
            return
        }

        val deviceId = sharedModel.currentAccount.value?.guid ?: ""
        viewModel.generatePrintText(
            cacheDir = cacheDir,
            deviceId = deviceId
        ) { fileName ->
            if (fileName != null) {
                openFile(fileName)
            } else {
                Toast.makeText(requireContext(), getString(R.string.error_while_print), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun printViaWebhook() {
        viewModel.sendToWebhook { success, message ->
            if (success) {
                Toast.makeText(requireContext(), getString(R.string.webhook_print_success), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.webhook_print_error, message),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private suspend fun notReadyToProcess(): Boolean {
        val messageRes = viewModel.processBlockMessage() ?: return false
        AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.warning))
            .setMessage(getString(messageRes))
            .setPositiveButton(getString(R.string.OK), null)
            .show()
        return true
    }

    private fun saveInProgress(progress: Boolean) {
        binding?.apply {
            menuProgress.visibility = if (progress) View.VISIBLE else View.GONE
        }
    }

    private fun receiptPreview() {
        if (fiscalServiceNotReady()) return
        val guid = viewModel.getGuid()
        fiscalModel.getReceipt(guid)
    }

    private fun onFiscalServiceResult(result: OperationResult?) {
        val context = context ?: return
        result ?: return
        // The LiveData outlives this screen and replays to the next one, while a fiscal
        // call can finish after the user has moved on to another order. Each result is
        // consumed once, and only by the order it belongs to.
        fiscalModel.clearOperationResult()
        if (result.orderGuid != viewModel.getGuid()) return
        if (result.success) {
            if (result.fileId.isNotBlank()) {
                openFile(result.fileId)
            } else if (result.receiptId.isNotBlank()) {
                if (result.message.isNotBlank()) {
                    Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                }
                viewModel.saveRegisteredDocument()
            } else {
                Toast.makeText(
                    context,
                    result.message.ifBlank { getString(R.string.operation_successful) },
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            saveInProgress(false)
            val msg = "${getString(R.string.fiscal_service_error)}:\n${result.message}"
            AlertDialog.Builder(context)
                .setTitle(getString(R.string.error))
                .setMessage(msg)
                .setPositiveButton(getString(R.string.OK), null)
                .show()
        }
    }

    private fun fiscalServiceNotReady(): Boolean {
        if (fiscalModel.isNotReady()) {
            AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.warning))
                .setMessage(getString(R.string.error_fiscal_not_ready))
                .setPositiveButton(getString(R.string.action_settings)) { _, _ ->
                    view?.findNavController()?.navigate(R.id.action_orderFragment_to_fiscalFragment)
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
            return true
        }
        return false
    }

    private fun openFile(fileName: String) {
        val file = sharedModel.fileInCache(fileName)
        val extension = fileName.fileExtension()

        if (printerModel.readyToPrint() && extension == "txt") {
            printerModel.printTextFile(file.path)
            return
        }

        val mime = MimeTypeMap.getSingleton()
        val type = mime.getMimeTypeFromExtension(extension)
        val uri = FileProvider.getUriForFile(
            requireContext(),
            "ua.com.programmer.agentventa",
            file
        )

        val intent = Intent(Intent.ACTION_VIEW)
        intent.setDataAndType(uri, type)
        intent.flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(requireContext(), getString(R.string.error_open_file), Toast.LENGTH_SHORT).show()
        }

        if (viewModel.saveResult.value == true) {
            view?.findNavController()?.popBackStack()
        }
    }

    private fun checkPrinterPermissionGranted() {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ActivityCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            ActivityCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.BLUETOOTH
            ) == PackageManager.PERMISSION_GRANTED && ActivityCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.BLUETOOTH_ADMIN
            ) == PackageManager.PERMISSION_GRANTED
        }
        printerModel.onCheckPermission(granted)
    }

    private fun showPrinterState(state: String) {
        if (state.isEmpty()) return
        val text = getText(R.string.error_while_print).toString()+": "+state
        Snackbar.make(requireView(), text, Snackbar.LENGTH_INDEFINITE)
            .setAction(getString(R.string.OK)) {
                printerModel.setStatus("")
            }
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (sharedModel.isCurrentDocumentScreen(screenToken)) {
            fiscalModel.clearOperationResult()
            sharedModel.clearActions()
            viewModel.onDestroy()
        }
        _binding = null
    }
}

private class OrderViewPagerAdapter(fragment: Fragment): FragmentStateAdapter(fragment) {

    override fun getItemCount(): Int = 3

    override fun createFragment(position: Int): Fragment {
        val fragment: Fragment = when (position) {
            1 -> OrderPageContent()
            2 -> OrderPageContentPrevious()
            else -> OrderPageTitle()
        }
        return fragment
    }

}