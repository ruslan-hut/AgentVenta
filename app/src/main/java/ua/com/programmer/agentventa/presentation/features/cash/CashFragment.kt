package ua.com.programmer.agentventa.presentation.features.cash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.navigation.findNavController
import androidx.navigation.fragment.navArgs
import dagger.hilt.android.AndroidEntryPoint
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.entity.getSumFormatted
import ua.com.programmer.agentventa.databinding.CashFragmentBinding
import ua.com.programmer.agentventa.presentation.common.viewmodel.SharedViewModel
import ua.com.programmer.agentventa.utility.Constants

@AndroidEntryPoint
class CashFragment: Fragment(), MenuProvider {

    private val viewModel: CashViewModel by viewModels()
    private val sharedModel: SharedViewModel by activityViewModels()
    private val navigationArgs: CashFragmentArgs by navArgs()
    private var _binding: CashFragmentBinding? = null
    private val binding get() = _binding!!
    private var screenToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.setCurrentDocument(navigationArgs.cashGuid)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = CashFragmentBinding.inflate(layoutInflater)
        binding.lifecycleOwner = viewLifecycleOwner

        binding.isFiscal.setOnCheckedChangeListener { _, isChecked ->
            val isFiscal = if(isChecked) 1 else 0
            viewModel.onEditFiscal(isFiscal)
        }

        val menuHost : MenuHost = requireActivity()
        menuHost.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)

        viewModel.document.observe(this.viewLifecycleOwner) {
            var title = getString(R.string.header_cash_list)
            if (it != null) {
                title += " ${it.number}"
            }
            (activity as AppCompatActivity).supportActionBar?.title = title
            sharedModel.setDocumentGuid(
                Constants.DOCUMENT_CASH,
                it?.guid ?: "",
                it?.companyGuid ?: "",
                )
            viewModel.setClient(navigationArgs.clientGuid)
        }

        sharedModel.selectClientAction = { client, popUp ->
            viewModel.onClientClick(client, popUp)
        }

        sharedModel.selectParentDocumentAction = { debt, popUp ->
            viewModel.onParentDocumentSelected(debt)
            popUp()
        }

        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        screenToken = sharedModel.attachDocumentScreen()
        viewModel.document.observe(this.viewLifecycleOwner) {
            val options = sharedModel.options
            binding.apply {
                docNumber.text = it.number.toString()
                docDate.text = it.date
                docCompany.setText(it.company)
                docClient.setText(it.client)
                isFiscal.text = "" //it.fiscalNumber.toString()
                isFiscal.isChecked = it.isFiscal > 0
                docParentDocument.setText(it.reference.ifBlank { it.referenceGuid })
                docNotes.setText(it.notes)

                if (it.sum > 0) {
                    docSum.setText(it.getSumFormatted())
                }

                titleCompany.visibility = if (options.useCompanies) View.VISIBLE else View.GONE

                if (it.isSent == 1) {
                    docCompany.isEnabled = false
                    docClient.isEnabled = false
                    docSum.isEnabled = false
                    docNotes.isEnabled = false
                    isFiscal.isEnabled = false
                    docParentDocument.isEnabled = false
                    fabSave.visibility = View.GONE
                } else {
                    docCompany.isEnabled = true
                    docClient.isEnabled = true
                    docSum.isEnabled = true
                    docNotes.isEnabled = true
                    isFiscal.isEnabled = true
                    docParentDocument.isEnabled = true
                    fabSave.visibility = View.VISIBLE
                }
            }
        }
        binding.docCompany.setOnClickListener {
            openCompanies()
        }
        binding.docClient.setOnClickListener {
            openClients()
        }
        binding.docParentDocument.setOnClickListener {
            openParentDocuments()
        }
        binding.docNotes.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                viewModel.onEditNotes(binding.docNotes.text.toString())
            }
        }
        binding.docSum.setOnEditorActionListener { _, actionId, _ -> onEditTextAction(actionId) }
        binding.docSum.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) commitSum()
        }
        binding.fabSave.setOnClickListener { saveDocument() }

        viewModel.saveResult.observe(this.viewLifecycleOwner) {
            it ?: return@observe
            if (it) {
                Toast.makeText(requireContext(), getString(R.string.data_saved), Toast.LENGTH_SHORT).show()
                view.findNavController().popBackStack()
            } else {
                AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.error))
                    .setMessage(getString(R.string.data_not_saved))
                    .setPositiveButton(getString(R.string.OK), null)
                    .show()
            }
        }
    }

    override fun onPause() {
        commitSum()
        super.onPause()
    }

    private fun commitSum() {
        val binding = _binding ?: return
        viewModel.onEditSum(binding.docSum.text.toString().replace(",","."))
    }

    private fun onEditTextAction(actionId: Int): Boolean {
        if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_NEXT) {
            commitSum()
            return true
        }
        return false
    }

    fun openClients() {
        val action = CashFragmentDirections.actionCashFragmentToClientListFragment(
            modeSelect = true
        )
        view?.findNavController()?.navigate(action)
    }

    fun openCompanies() {
        val action = CashFragmentDirections.actionCashFragmentToCompanyListFragment()
        view?.findNavController()?.navigate(action)
    }

    private fun openParentDocuments() {
        val cash = viewModel.document.value ?: return
        if (cash.isSent == 1) return
        if (cash.clientGuid.isEmpty()) {
            Toast.makeText(requireContext(), getString(R.string.error_cannot_process), Toast.LENGTH_SHORT).show()
            return
        }
        val action = CashFragmentDirections.actionCashFragmentToParentDocumentListFragment(
            clientGuid = cash.clientGuid,
            companyGuid = cash.companyGuid,
        )
        view?.findNavController()?.navigate(action)
    }

    override fun onDestroy() {
        if (sharedModel.isCurrentDocumentScreen(screenToken)) {
            sharedModel.clearActions()
            viewModel.onDestroy()
        }

        _binding = null
        super.onDestroy()
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
        menuInflater.inflate(R.menu.menu_document_fab, menu)
    }

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
        when (menuItem.itemId) {
            R.id.edit_document -> viewModel.enableEdit()
            R.id.delete_document -> {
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

    private fun saveDocument() {
        // Update sum from input field first
        val enteredSum = binding.docSum.text.toString().replace(",",".")
        commitSum()

        // Validate document before saving
        if (notReadyToProcess()) return

        // Save document
        viewModel.saveDocument(enteredSum)
    }

    private fun notReadyToProcess(): Boolean {
        val cash = viewModel.document.value ?: return true

        if (cash.clientGuid.isEmpty()) {
            AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.warning))
                .setMessage(getString(R.string.error_cannot_process))
                .setPositiveButton(getString(R.string.OK), null)
                .show()
            return true
        }

        val sum = binding.docSum.text.toString().replace(",",".").toDoubleOrNull() ?: 0.0
        if (sum <= 0.0) {
            AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.warning))
                .setMessage(getString(R.string.error_cannot_process))
                .setPositiveButton(getString(R.string.OK), null)
                .show()
            return true
        }

        return false
    }


}
