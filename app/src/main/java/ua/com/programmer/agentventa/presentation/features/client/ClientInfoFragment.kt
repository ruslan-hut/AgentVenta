package ua.com.programmer.agentventa.presentation.features.client

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import dagger.hilt.android.AndroidEntryPoint
import com.google.android.material.color.MaterialColors
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.entity.LClient
import ua.com.programmer.agentventa.data.local.entity.hasLocation
import ua.com.programmer.agentventa.databinding.ClientFragmentBinding
import ua.com.programmer.agentventa.extensions.format
import ua.com.programmer.agentventa.extensions.formatAsInt
import ua.com.programmer.agentventa.extensions.visibleIf
import ua.com.programmer.agentventa.extensions.visibleOrInvisibleIf
import ua.com.programmer.agentventa.presentation.common.viewmodel.SharedViewModel

@AndroidEntryPoint
class ClientInfoFragment: Fragment(){
    private val viewModel: ClientViewModel by activityViewModels()
    private val sharedModel: SharedViewModel by activityViewModels()
    private var _binding: ClientFragmentBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = ClientFragmentBinding.inflate(inflater,container,false)
        binding.lifecycleOwner = viewLifecycleOwner
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val clientRecycler = binding.clientImageList
        clientRecycler.layoutManager = GridLayoutManager(requireContext(), 3)
        val adapter = ClientImageAdapter(
            onItemClicked = {
                val action = ClientFragmentDirections.actionClientMenuFragmentToClientImageFragment(
                    imageGuid = it.guid
                )
                binding.root.findNavController().navigate(action)
            },
            onItemLongClicked = {
                viewModel.setDefaultImage(it)
            },
            sharedModel::loadClientImage
        )
        clientRecycler.adapter = adapter

        viewModel.client.observe(viewLifecycleOwner) { client ->
            client?.let { updateView(it) }
        }

        viewModel.clientImages.observe(viewLifecycleOwner) {
            adapter.submitList(it)
        }

        binding.fab.setOnClickListener {
            val action = ClientFragmentDirections.actionClientMenuFragmentToCameraFragment(
                clientGuid = viewModel.client.value?.guid ?: ""
            )
            binding.root.findNavController().navigate(action)
        }
    }

    private fun updateView(client: LClient) {
        binding.apply {
            itemName.text = client.description
            itemGroup.text = client.groupName
            itemCode.text = client.code
            itemPrice.text = sharedModel.priceTypes
                .find { it.priceType == client.priceType }?.description
                ?: client.priceType
            itemDiscount.text = client.discount.formatAsInt(1,"-", "%")
            lineBonus.visibleIf(client.bonus != 0.0)
            itemBonus.text = client.bonus.format(2,"-")
            itemDebt.text = client.debt.format(2,"-.--")
            // Bases without debt control send nothing, so "No" on every client would be noise.
            val showDebtControl = client.debtControl || client.debtOverdue
            lineDebtControl.visibleIf(showDebtControl)
            lineDebtDays.visibleIf(showDebtControl)
            lineDebtOverdue.visibleIf(showDebtControl)
            itemDebtControl.text = getString(if (client.debtControl) R.string.yes else R.string.no)
            itemDebtDays.text = client.debtDays.toString()
            itemDebtOverdue.text = getString(if (client.debtOverdue) R.string.yes else R.string.no)
            itemDebtOverdue.setTextColor(
                if (client.debtOverdue) MaterialColors.getColor(itemDebtOverdue, androidx.appcompat.R.attr.colorError)
                else MaterialColors.getColor(itemDebtControl, com.google.android.material.R.attr.colorOnSurfaceVariant)
            )
            itemPhone.text = client.phone
            itemAddress.text = client.address
            itemInfo.text = client.notes //maybe something else
            itemAddressIcon.visibleOrInvisibleIf(client.hasLocation())

            addOrder.setOnClickListener {
                val action = ClientFragmentDirections.actionClientMenuFragmentToOrderFragment(
                    orderGuid = "",
                    clientGuid = client.guid,
                )
                root.findNavController().navigate(action)
            }
            addCash.setOnClickListener {
                val action = ClientFragmentDirections.actionClientMenuFragmentToCashFragment(
                    cashGuid = "",
                    clientGuid = client.guid,
                )
                root.findNavController().navigate(action)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}