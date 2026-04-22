package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.fadevt.kismetcompanion.databinding.FragmentAboutBinding

class AboutFragment : Fragment() {

    private var _binding: FragmentAboutBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentAboutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.aboutVersionName.text = BuildConfig.VERSION_NAME
        binding.aboutVersionCode.text = BuildConfig.VERSION_CODE.toString()
        binding.aboutPackage.text = BuildConfig.APPLICATION_ID
        binding.aboutAndroid.text =
            "${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT})"
        binding.aboutDevice.text =
            "${android.os.Build.BRAND} ${android.os.Build.MODEL}"
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
