package com.example.banyuapplication.model

data class User(
    val uid: String = "",
    val email: String = "",
    val name: String = "",
    val photoUrl: String = "",
    val devices: Map<String, Boolean> = mapOf()
)
