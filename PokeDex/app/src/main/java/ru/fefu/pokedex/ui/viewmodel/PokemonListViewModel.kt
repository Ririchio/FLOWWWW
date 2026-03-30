package ru.fefu.pokedex.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.fefu.pokedex.data.model.PokemonListItem
import ru.fefu.pokedex.data.repository.PokemonRepository

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@HiltViewModel
class PokemonListViewModel @Inject constructor(
    private val repository: PokemonRepository
) : ViewModel() {

    private val searchInput = MutableStateFlow("")
    private val selectedFilter = MutableStateFlow(PokemonListFilter.ALL)
    private val refreshEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val appliedSearchQuery = searchInput
        .map(String::trim)
        .debounce(350)
        .distinctUntilChanged()

    private val listLoadState: StateFlow<PokemonListLoadState> = refreshEvents
        .onStart { emit(Unit) }
        .flatMapLatest {
            flow<PokemonListLoadState> {
                emit(PokemonListLoadState.Loading)
                emit(
                    PokemonListLoadState.Success(
                        repository.fetchPokemonList(limit = 50)
                    )
                )
            }.catch { throwable ->
                emit(
                    PokemonListLoadState.Error(
                        throwable.message ?: "Network error"
                    )
                )
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = PokemonListLoadState.Loading
        )

    val uiState: StateFlow<PokemonListUiState> = combine(
        listLoadState,
        repository.observeFavoriteIds(),
        searchInput,
        appliedSearchQuery,
        selectedFilter
    ) { loadState, favoriteIds, currentInput, query, filter ->
        when (loadState) {
            PokemonListLoadState.Loading -> {
                PokemonListUiState(
                    isLoading = true,
                    favoriteIds = favoriteIds,
                    searchQuery = currentInput,
                    selectedFilter = filter
                )
            }

            is PokemonListLoadState.Error -> {
                PokemonListUiState(
                    favoriteIds = favoriteIds,
                    error = loadState.message,
                    searchQuery = currentInput,
                    selectedFilter = filter
                )
            }

            is PokemonListLoadState.Success -> {
                PokemonListUiState(
                    items = loadState.items.applySearchAndFilter(
                        query = query,
                        filter = filter,
                        favoriteIds = favoriteIds
                    ),
                    favoriteIds = favoriteIds,
                    searchQuery = currentInput,
                    selectedFilter = filter
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PokemonListUiState(isLoading = true)
    )

    fun refresh() {
        refreshEvents.tryEmit(Unit)
    }

    fun onSearchChanged(query: String) {
        searchInput.update { query }
    }

    fun clearSearch() {
        searchInput.update { "" }
    }

    fun setFilter(filter: PokemonListFilter) {
        selectedFilter.update { filter }
    }

    fun toggleFavorite(item: PokemonListItem) {
        viewModelScope.launch {
            if (uiState.value.favoriteIds.contains(item.id)) {
                repository.removeFavorite(item.id)
            } else {
                repository.addFavorite(item.id, item.name, item.imageUrl)
            }
        }
    }
}

data class PokemonListUiState(
    val isLoading: Boolean = false,
    val items: List<PokemonListItem> = emptyList(),
    val favoriteIds: Set<Int> = emptySet(),
    val error: String? = null,
    val searchQuery: String = "",
    val selectedFilter: PokemonListFilter = PokemonListFilter.ALL
) {
    val isEmpty: Boolean
        get() = !isLoading && error == null && items.isEmpty()
}

enum class PokemonListFilter {
    ALL,
    FAVORITES
}

private sealed class PokemonListLoadState {
    object Loading : PokemonListLoadState()

    data class Success(
        val items: List<PokemonListItem>
    ) : PokemonListLoadState()

    data class Error(
        val message: String
    ) : PokemonListLoadState()
}

private fun List<PokemonListItem>.applySearchAndFilter(
    query: String,
    filter: PokemonListFilter,
    favoriteIds: Set<Int>
): List<PokemonListItem> {
    return asSequence()
        .filter { pokemon ->
            filter != PokemonListFilter.FAVORITES || favoriteIds.contains(pokemon.id)
        }
        .filter { pokemon ->
            query.isEmpty() ||
                    pokemon.name.contains(query, ignoreCase = true) ||
                    pokemon.id.toString().contains(query)
        }
        .toList()
}